package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.MAX_OUTPUT_TOKENS
import com.muyuchat.core.engine.ReasoningMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
// P9/S14: private→internal（跨区入口：迁移的模型切换复合区引用）
internal fun GenerationParamsQuickDialog(
    params: GenerationParams,
    onDismiss: () -> Unit,
    onApply: (GenerationParams) -> Unit
) {
    var temperatureText by remember(params) { mutableStateOf(params.temperature.cleanParamText()) }
    var topPText by remember(params) { mutableStateOf(params.topP.cleanParamText()) }
    var topKText by remember(params) { mutableStateOf(params.topK.toString()) }
    var minPText by remember(params) { mutableStateOf(params.minP.cleanParamText()) }
    var repeatPenaltyText by remember(params) { mutableStateOf(params.repeatPenalty.cleanParamText()) }
    var nPredictText by remember(params) { mutableStateOf(params.nPredict.toString()) }
    var nCtxText by remember(params) { mutableStateOf(params.nCtx.toString()) }
    var historyLimitText by remember(params) { mutableStateOf(params.historyLimit.toString()) }
    var reasoningMode by remember(params) { mutableStateOf(params.reasoningMode) }
    var errorText by remember { mutableStateOf<String?>(null) }

    // parseFloat / parseInt 与 confirmButton 的 onClick 都不是 Composable 作用域，不能在那里直接调
    // stringResource，因此在 composable 顶层取值，再由纯函数按位置占位符填充。
    val floatRangeErrorTemplate = stringResource(R.string.chat_generation_params_dialog_error_float_range)
    val intRangeErrorTemplate = stringResource(R.string.chat_generation_params_dialog_error_int_range)
    val repeatPenaltyLabel = stringResource(R.string.chat_generation_params_dialog_repeat_penalty)
    val nPredictLabel = stringResource(R.string.chat_generation_params_dialog_max_output_tokens)
    val historyLimitLabel = stringResource(R.string.chat_generation_params_dialog_history_limit_label)

    fun parseFloat(label: String, value: String, min: Float, max: Float): Float? {
        val parsed = value.trim().toFloatOrNull()
        if (parsed == null || !parsed.isFinite() || parsed !in min..max) {
            errorText = floatRangeErrorTemplate.format(label, min.cleanParamText(), max.cleanParamText())
            return null
        }
        return parsed
    }

    fun parseInt(label: String, value: String, min: Int, max: Int): Int? {
        val parsed = value.trim().toIntOrNull()
        if (parsed == null || parsed !in min..max) {
            errorText = intRangeErrorTemplate.format(label, min, max)
            return null
        }
        return parsed
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_generation_params_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(R.string.chat_generation_params_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaTextField(value = temperatureText, onValueChange = { temperatureText = it; errorText = null }, label = { Text("temperature") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                McaTextField(value = topPText, onValueChange = { topPText = it; errorText = null }, label = { Text("top_p") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                McaTextField(value = topKText, onValueChange = { topKText = it; errorText = null }, label = { Text("top_k") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                McaTextField(value = minPText, onValueChange = { minPText = it; errorText = null }, label = { Text("min_p") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                McaTextField(value = repeatPenaltyText, onValueChange = { repeatPenaltyText = it; errorText = null }, label = { Text(repeatPenaltyLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                McaTextField(value = nPredictText, onValueChange = { nPredictText = it; errorText = null }, label = { Text(nPredictLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                McaTextField(
                    value = nCtxText,
                    onValueChange = { nCtxText = it; errorText = null },
                    label = { Text(stringResource(R.string.chat_generation_params_dialog_context_window_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.chat_generation_params_dialog_context_window_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaTextField(
                    value = historyLimitText,
                    onValueChange = { historyLimitText = it; errorText = null },
                    label = { Text(stringResource(R.string.chat_generation_params_dialog_history_limit_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.chat_generation_params_dialog_history_limit_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val currentHistoryLimit = historyLimitText.trim().toIntOrNull()
                    listOf(0, 8, 16, 32).forEach { value ->
                        McaChip(
                            selected = currentHistoryLimit == value,
                            onClick = {
                                historyLimitText = value.toString()
                                errorText = null
                            },
                            label = {
                                Text(
                                    if (value == 0) {
                                        stringResource(
                                            R.string.chat_generation_params_dialog_history_limit_auto
                                        )
                                    } else {
                                        value.toString()
                                    }
                                )
                            }
                        )
                    }
                }
                Text(stringResource(R.string.chat_generation_params_dialog_reasoning_mode), style = MaterialTheme.typography.labelLarge)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReasoningMode.entries.forEach { mode ->
                        McaChip(
                            selected = reasoningMode == mode,
                            onClick = { reasoningMode = mode },
                            label = { Text(mode.shortLabel()) }
                        )
                    }
                }
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,onClick = {
                val temperature = parseFloat("temperature", temperatureText, 0f, 2f) ?: return@McaButton
                val topP = parseFloat("top_p", topPText, 0f, 1f) ?: return@McaButton
                val topK = parseInt("top_k", topKText, 0, 1000) ?: return@McaButton
                val minP = parseFloat("min_p", minPText, 0f, 1f) ?: return@McaButton
                val repeatPenalty = parseFloat(repeatPenaltyLabel, repeatPenaltyText, 0.5f, 2f) ?: return@McaButton
                val nPredict = parseInt(nPredictLabel, nPredictText, 16, MAX_OUTPUT_TOKENS) ?: return@McaButton
                val nCtxError = validateChatContextLength(nCtxText, nPredict)
                if (nCtxError != null) {
                    errorText = nCtxError
                    return@McaButton
                }
                val nCtx = nCtxText.trim().toInt()
                val historyLimit = parseInt(historyLimitLabel, historyLimitText, 0, 512) ?: return@McaButton
                onApply(params.copy(temperature = temperature, topP = topP, topK = topK, minP = minP, repeatPenalty = repeatPenalty, nPredict = nPredict, nCtx = nCtx, historyLimit = historyLimit, reasoningMode = reasoningMode, hideReasoning = reasoningMode == ReasoningMode.OFF))
            }) { Text(stringResource(R.string.chat_generation_params_dialog_apply)) }
        },
        dismissButton = { McaButton(style = McaButtonStyle.Text,onClick = onDismiss) { Text(stringResource(R.string.chat_generation_params_dialog_cancel)) } }
    )
}
