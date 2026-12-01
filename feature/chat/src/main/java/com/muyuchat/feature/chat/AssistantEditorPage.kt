package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.engine.GenerationParamOverrideFields
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.ReasoningMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade

private const val MAX_ASSISTANT_SYSTEM_PROMPT_CHARS = 12_000

/**
 * 酒馆预设导入提示的语气。
 *
 * 这条提示的配色（error / primary）以前按文案里的中文关键词判定，英文界面下必然判错；
 * 现在由 [PresetImportNotice.tone] 这个非本地化信号决定，文案怎么翻译都不影响分支。
 */
private enum class PresetImportTone { INFO, ERROR }

/** 一条预设导入提示：[text] 是已本地化的文案，[tone] 才是稳定的机器可读判据。 */
private data class PresetImportNotice(val text: String, val tone: PresetImportTone)

/** 文本与语气一起保存/恢复，避免配置变更后文案与配色错配；只写两个字符串进 Bundle。 */
private val PresetImportNoticeSaver: Saver<PresetImportNotice?, Any> = Saver(
    save = { notice -> notice?.let { listOf(it.text, it.tone.name) } },
    restore = { saved ->
        val parts = saved as? List<*>
        val text = parts?.getOrNull(0) as? String
        val tone = (parts?.getOrNull(1) as? String)?.let { name ->
            PresetImportTone.entries.firstOrNull { entry -> entry.name == name }
        }
        if (text != null && tone != null) PresetImportNotice(text, tone) else null
    }
)

@Composable
internal fun AssistantEditorPage(
    assistant: AssistantUiItem?,
    memories: List<AssistantMemoryUiItem> = emptyList(),
    onBack: () -> Unit,
    selectedModelName: String?,
    selectedModelId: String?,
    selectedModelIsCloud: Boolean,
    modelGenerationPreset: GenerationParams = GenerationParams(),
    modelChoices: List<ChatModelChoice> = emptyList(),
    onDelete: (String) -> Unit,
    onSave: (AssistantEditorDraft) -> Boolean,
    onUpsertMemory: (assistantId: String, id: String?, scope: String, content: String) -> Deferred<Boolean> =
        { _, _, _, _ -> CompletableDeferred(false) },
    onDeleteMemory: (assistantId: String, id: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val storedGenerationParams = assistant?.let { item ->
        modelGenerationPreset.copy(
            nPredict = item.nPredict,
            temperature = item.temperature,
            topK = item.topK,
            topP = item.topP,
            minP = item.minP,
            repeatPenalty = item.repeatPenalty,
            presencePenalty = item.presencePenalty,
            frequencyPenalty = item.frequencyPenalty,
            stopWords = item.stopWords,
            systemPrompt = item.systemPrompt,
            reasoningMode = item.reasoningMode,
            hideReasoning = item.reasoningMode == ReasoningMode.OFF
        )
    } ?: modelGenerationPreset
    val effectiveGenerationParams = assistant?.let { item ->
        GenerationParamOverrideFields.apply(
            modelGenerationPreset,
            storedGenerationParams,
            item.generationOverrideFields
        ).copy(systemPrompt = item.systemPrompt)
    } ?: modelGenerationPreset
    var name by remember(assistant?.id) { mutableStateOf(assistant?.name ?: "") }
    var avatar by remember(assistant?.id) { mutableStateOf(assistant?.avatar ?: "") }
    var tag by remember(assistant?.id) { mutableStateOf(assistant?.tag ?: "") }
    var prompt by remember(assistant?.id) {
        mutableStateOf((assistant?.systemPrompt ?: "").take(MAX_ASSISTANT_SYSTEM_PROMPT_CHARS))
    }
    var roleplayPresetId by remember(assistant?.id) {
        mutableStateOf(assistant?.let { RoleplayStylePresets.selectedPresetId(it.systemPrompt) })
    }
    var defaultModelMode by remember(assistant?.id) { mutableStateOf(assistant?.defaultModelMode ?: "follow_current") }
    var defaultModelId by remember(assistant?.id) { mutableStateOf(assistant?.defaultModelId) }
    var temperatureText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.temperature.cleanParamText()) }
    var topPText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.topP.cleanParamText()) }
    var topKText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.topK.toString()) }
    var minPText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.minP.cleanParamText()) }
    var repeatPenaltyText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.repeatPenalty.cleanParamText()) }
    var presencePenaltyText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.presencePenalty.cleanParamText()) }
    var frequencyPenaltyText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.frequencyPenalty.cleanParamText()) }
    var nPredictText by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.nPredict.toString()) }
    var stopWordsText by remember(assistant?.id) { mutableStateOf(JSONArray(effectiveGenerationParams.stopWords).toString()) }
    var reasoningMode by remember(assistant?.id) { mutableStateOf(effectiveGenerationParams.reasoningMode) }
    var memoryEnabled by remember(assistant?.id) { mutableStateOf(assistant?.memoryEnabled ?: false) }
    var memorySummaryIntervalText by remember(assistant?.id) {
        mutableStateOf((assistant?.memorySummaryInterval ?: 12).coerceIn(2, 100).toString())
    }
    var showMemoryManager by remember(assistant?.id) { mutableStateOf(false) }
    var webSearchEnabled by remember(assistant?.id) { mutableStateOf(assistant?.webSearchEnabled ?: false) }
    var fileContextEnabled by remember(assistant?.id) { mutableStateOf(assistant?.fileContextEnabled ?: true) }
    var roleplayPresetMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var modelPickerOpen by rememberSaveable(assistant?.id) { mutableStateOf(false) }
    var presetImportNotice by rememberSaveable(assistant?.id, stateSaver = PresetImportNoticeSaver) {
        mutableStateOf<PresetImportNotice?>(null)
    }
    var presetImporting by rememberSaveable(assistant?.id) { mutableStateOf(false) }
    var advancedSamplingExpanded by rememberSaveable(assistant?.id) { mutableStateOf(false) }
    var saveError by rememberSaveable(assistant?.id) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    // i18n: stringResource 只能在 composable 作用域里取。下面几条会被 ActivityResult 回调、
    // onClick 与 saveError 等非 composable 闭包复用，先在这里解析成普通字符串让闭包捕获；
    // 带 %1$s 的格式串在闭包里用 context.getString 取，资源文件仍是唯一的文案来源。
    val presetReadingMessage = stringResource(R.string.assistant_editor_page_preset_reading)
    val presetUnreadableMessage = stringResource(R.string.assistant_editor_page_preset_file_unreadable)
    val presetFallbackName = stringResource(R.string.assistant_editor_page_preset_fallback_name)
    val unnamedAssistantLabel = stringResource(R.string.assistant_editor_page_unnamed_assistant)
    val saveDraftPreservedMessage = stringResource(R.string.assistant_editor_page_save_draft_preserved)
    val presetImportScope = rememberCoroutineScope()
    val presetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            presetImporting = true
            presetImportNotice = PresetImportNotice(presetReadingMessage, PresetImportTone.INFO)
            presetImportScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = requireNotNull(context.contentResolver.openInputStream(uri)) {
                            presetUnreadableMessage
                        }.use { stream -> readSillyTavernPresetJson(stream) }
                        SillyTavernPresetCodec.parse(
                            rawJson = json,
                            fallbackName = uri.lastPathSegment?.substringAfterLast('/') ?: presetFallbackName
                        )
                    }
                }
                result.onSuccess { preset ->
                    preset.temperature?.let { temperatureText = it.cleanParamText() }
                    preset.topP?.let { topPText = it.cleanParamText() }
                    preset.topK?.let { topKText = it.toString() }
                    preset.minP?.let { minPText = it.cleanParamText() }
                    preset.repeatPenalty?.let { repeatPenaltyText = it.cleanParamText() }
                    preset.presencePenalty?.let { presencePenaltyText = it.cleanParamText() }
                    preset.frequencyPenalty?.let { frequencyPenaltyText = it.cleanParamText() }
                    preset.maxTokens?.let { nPredictText = it.coerceIn(16, 65_536).toString() }
                    preset.stopWords?.let { stopWordsText = JSONArray(it).toString() }
                    preset.promptAppendix?.let { appendix ->
                        prompt = SillyTavernPresetCodec.mergePromptAppendix(prompt, appendix)
                    }
                    advancedSamplingExpanded = true
                    // 成功路径的语气固定为 INFO：判据是 tone，不是文案里有没有某个词。
                    presetImportNotice = PresetImportNotice(
                        text = when {
                            preset.promptAppendix != null -> context.getString(
                                R.string.assistant_editor_page_preset_imported_merged,
                                preset.name
                            )
                            preset.ignoredPromptFields.isNotEmpty() -> context.getString(
                                R.string.assistant_editor_page_preset_imported_template_skipped,
                                preset.name
                            )
                            else -> context.getString(
                                R.string.assistant_editor_page_preset_imported_plain,
                                preset.name
                            )
                        },
                        tone = PresetImportTone.INFO
                    )
                }.onFailure { error ->
                    // 失败路径显式发 ERROR 语气，UI 不再从文案里找中文关键词。
                    presetImportNotice = PresetImportNotice(
                        text = context.getString(
                            R.string.assistant_editor_page_preset_import_failed,
                            error.message ?: context.getString(
                                R.string.assistant_editor_page_preset_import_failed_hint
                            )
                        ),
                        tone = PresetImportTone.ERROR
                    )
                }
                presetImporting = false
            }
        }
    }
    fun buildDraft(id: String?, draftName: String = name): AssistantEditorDraft {
        val parsedTemperature = temperatureText.toAssistantFloat(effectiveGenerationParams.temperature, 0f, 2f)
        val parsedTopP = topPText.toAssistantFloat(effectiveGenerationParams.topP, 0f, 1f)
        val parsedNPredict = nPredictText.toAssistantInt(effectiveGenerationParams.nPredict, 16, 65_536)
        val parsedTopK = topKText.toAssistantInt(effectiveGenerationParams.topK, 0, 1000)
        val parsedMinP = minPText.toAssistantFloat(effectiveGenerationParams.minP, 0f, 1f)
        val parsedRepeatPenalty = repeatPenaltyText.toAssistantFloat(effectiveGenerationParams.repeatPenalty, 0.5f, 2f)
        val parsedPresencePenalty = presencePenaltyText.toAssistantFloat(effectiveGenerationParams.presencePenalty, -2f, 2f)
        val parsedFrequencyPenalty = frequencyPenaltyText.toAssistantFloat(effectiveGenerationParams.frequencyPenalty, -2f, 2f)
        val parsedStopWords = stopWordsText.toAssistantStopWords(effectiveGenerationParams.stopWords)
        val draftParams = modelGenerationPreset.copy(
            temperature = parsedTemperature,
            topP = parsedTopP,
            nPredict = parsedNPredict,
            topK = parsedTopK,
            minP = parsedMinP,
            repeatPenalty = parsedRepeatPenalty,
            presencePenalty = parsedPresencePenalty,
            frequencyPenalty = parsedFrequencyPenalty,
            stopWords = parsedStopWords,
            reasoningMode = reasoningMode
        )
        return AssistantEditorDraft(
            id = id,
            name = draftName,
            avatar = avatar,
            tag = tag,
            systemPrompt = prompt,
            defaultModelMode = defaultModelMode,
            defaultModelId = defaultModelId,
            temperature = parsedTemperature,
            topP = parsedTopP,
            nPredict = parsedNPredict,
            reasoningMode = reasoningMode,
            memoryEnabled = memoryEnabled,
            memorySummaryInterval = memorySummaryIntervalText.toAssistantInt(assistant?.memorySummaryInterval ?: 12, 2, 100),
            webSearchEnabled = webSearchEnabled,
            fileContextEnabled = fileContextEnabled,
            topK = parsedTopK,
            minP = parsedMinP,
            repeatPenalty = parsedRepeatPenalty,
            presencePenalty = parsedPresencePenalty,
            frequencyPenalty = parsedFrequencyPenalty,
            stopWords = parsedStopWords,
            generationOverrideFields = GenerationParamOverrideFields.changedSemanticFields(
                modelGenerationPreset,
                draftParams
            )
        )
    }

    fun useModelPresetGenerationParams() {
        temperatureText = modelGenerationPreset.temperature.cleanParamText()
        topPText = modelGenerationPreset.topP.cleanParamText()
        topKText = modelGenerationPreset.topK.toString()
        minPText = modelGenerationPreset.minP.cleanParamText()
        repeatPenaltyText = modelGenerationPreset.repeatPenalty.cleanParamText()
        presencePenaltyText = modelGenerationPreset.presencePenalty.cleanParamText()
        frequencyPenaltyText = modelGenerationPreset.frequencyPenalty.cleanParamText()
        nPredictText = modelGenerationPreset.nPredict.toString()
        stopWordsText = JSONArray(modelGenerationPreset.stopWords).toString()
        reasoningMode = modelGenerationPreset.reasoningMode
    }

    fun submitDraft(draft: AssistantEditorDraft, closeOnSuccess: Boolean) {
        saveError = null
        if (!onSave(draft)) {
            // 文案在页面顶层由 stringResource 解析后捕获；这里不是 composable 作用域，不拼文案。
            saveError = saveDraftPreservedMessage
            return
        }
        if (closeOnSuccess) onBack()
    }

    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Shared icon button: same 48dp target and 24dp glyph as the previous IconButton,
            // now with the layer-phase press weight; the accessible name stays on the button.
            McaIconButton(
                contentDescription = stringResource(
                    R.string.assistant_editor_page_back_content_description
                ),
                onClick = onBack,
                glyphSize = McaIconSize.L
            ) {
                Icon(McaIcons.Back, contentDescription = null)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(
                        if (assistant == null) R.string.assistant_editor_page_title_new
                        else R.string.assistant_editor_page_title_edit
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(R.string.assistant_editor_page_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 88.dp)
        ) {
                item {
                    Text(
                        stringResource(R.string.assistant_editor_page_section_basics),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        McaTextField(
                            value = avatar,
                            onValueChange = { avatar = it.take(4) },
                            label = { Text(stringResource(R.string.assistant_editor_page_field_avatar)) },
                            singleLine = true,
                            modifier = Modifier.weight(0.72f)
                        )
                        McaTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text(stringResource(R.string.assistant_editor_page_field_name)) },
                            singleLine = true,
                            modifier = Modifier.weight(1.28f)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    McaTextField(
                        value = tag,
                        onValueChange = { tag = it.take(24) },
                        label = { Text(stringResource(R.string.assistant_editor_page_field_tag)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.assistant_editor_page_section_roleplay_style),
                                style = MaterialTheme.typography.labelMedium
                            )
                            Text(
                                stringResource(R.string.assistant_editor_page_roleplay_style_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Box {
                            McaButton(style = McaButtonStyle.Text,onClick = { roleplayPresetMenuExpanded = true }) {
                                Text(
                                    RoleplayStylePresets.all.firstOrNull { it.id == roleplayPresetId }?.name
                                        ?: stringResource(R.string.assistant_editor_page_select_preset)
                                )
                            }
                            DropdownMenu(
                                expanded = roleplayPresetMenuExpanded,
                                onDismissRequest = { roleplayPresetMenuExpanded = false }
                            ) {
                                RoleplayStylePresets.all.forEach { preset ->
                                    DropdownMenuItem(
                                        text = { Text(preset.name) },
                                        onClick = {
                                            roleplayPresetMenuExpanded = false
                                            roleplayPresetId = preset.id
                                            prompt = RoleplayStylePresets.withPresetPrompt(prompt, preset)
                                            temperatureText = preset.temperature.cleanParamText()
                                            topPText = preset.topP.cleanParamText()
                                            topKText = preset.topK.toString()
                                            repeatPenaltyText = preset.repeatPenalty.cleanParamText()
                                            nPredictText = preset.maxTokens.toString()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.assistant_editor_page_remove_style_note)) },
                                    onClick = {
                                        roleplayPresetMenuExpanded = false
                                        roleplayPresetId = null
                                        prompt = RoleplayStylePresets.withPresetPrompt(prompt, null)
                                    }
                                )
                            }
                        }
                    }
                    McaTextField(
                        value = prompt,
                        onValueChange = {
                            prompt = it.take(MAX_ASSISTANT_SYSTEM_PROMPT_CHARS)
                            roleplayPresetId = RoleplayStylePresets.selectedPresetId(prompt)
                        },
                        label = { Text(stringResource(R.string.assistant_editor_page_field_system_prompt)) },
                        minLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    McaButton(style = McaButtonStyle.Text,onClick = {
                        prompt = GenerationParams().systemPrompt
                        roleplayPresetId = null
                    }) {
                        Text(stringResource(R.string.assistant_editor_page_restore_default_prompt))
                    }
                }
                item {
                    Text(
                        stringResource(R.string.assistant_editor_page_section_default_model),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // 2.0x font: the two binding labels can exceed one line; FlowRow wraps them
                    // while 1.0x keeps the original single row and 8dp gap.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        McaChip(
                            selected = defaultModelMode == "follow_current",
                            onClick = {
                                defaultModelMode = "follow_current"
                                defaultModelId = null
                            },
                            label = { Text(stringResource(R.string.assistant_editor_page_chip_follow_current)) }
                        )
                        McaChip(
                            selected = defaultModelMode != "follow_current",
                            enabled = selectedModelId != null,
                            onClick = {
                                defaultModelMode = if (selectedModelIsCloud) "cloud" else "local"
                                defaultModelId = selectedModelId
                            },
                            label = {
                                Text(
                                    when (defaultModelMode) {
                                        "cloud" -> stringResource(
                                            R.string.assistant_editor_page_chip_bound_cloud
                                        )
                                        "local" -> stringResource(
                                            R.string.assistant_editor_page_chip_bound_local
                                        )
                                        else -> stringResource(
                                            if (selectedModelIsCloud) {
                                                R.string.assistant_editor_page_chip_bind_current_cloud
                                            } else {
                                                R.string.assistant_editor_page_chip_bind_current_local
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                    Text(
                        when {
                            defaultModelMode == "follow_current" -> stringResource(
                                R.string.assistant_editor_page_model_follow_hint
                            )
                            defaultModelId.isNullOrBlank() -> stringResource(
                                R.string.assistant_editor_page_model_missing_hint
                            )
                            else -> stringResource(
                                R.string.assistant_editor_page_model_bound_hint,
                                assistant?.modelSummary ?: selectedModelName
                                    ?: stringResource(R.string.assistant_editor_page_bound_model_fallback)
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (modelChoices.isNotEmpty()) {
                        McaButton(style = McaButtonStyle.Text, onClick = { modelPickerOpen = true }) {
                            Text(
                                stringResource(
                                    if (defaultModelMode == "follow_current") {
                                        R.string.assistant_editor_page_pick_from_model_list
                                    } else {
                                        R.string.assistant_editor_page_change_bound_model
                                    }
                                )
                            )
                        }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.assistant_editor_page_section_capabilities),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        McaChip(selected = memoryEnabled, onClick = { memoryEnabled = !memoryEnabled }, label = { Text(stringResource(R.string.assistant_editor_page_chip_memory)) })
                        McaChip(selected = webSearchEnabled, onClick = { webSearchEnabled = !webSearchEnabled }, label = { Text(stringResource(R.string.assistant_editor_page_chip_web_search)) })
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    // 2.0x font: the second capability row is the one that overflows; FlowRow
                    // keeps its 1.0x single line intact and only wraps when needed.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        McaChip(selected = fileContextEnabled, onClick = { fileContextEnabled = !fileContextEnabled }, label = { Text(stringResource(R.string.assistant_editor_page_chip_file_context)) })
                        McaChip(selected = false, onClick = {}, enabled = false, label = { Text(stringResource(R.string.assistant_editor_page_chip_local_tools_reserved)) })
                    }
                    if (memoryEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        McaTextField(
                            value = memorySummaryIntervalText,
                            onValueChange = { value -> memorySummaryIntervalText = value.filter(Char::isDigit).take(3) },
                            label = {
                                Text(stringResource(R.string.assistant_editor_page_field_memory_interval))
                            },
                            supportingText = {
                                Text(stringResource(R.string.assistant_editor_page_memory_interval_range))
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (assistant != null) {
                        McaButton(style = McaButtonStyle.Text,onClick = { showMemoryManager = true }) {
                            Icon(McaIcons.Psychology, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.assistant_editor_page_manage_memory))
                        }
                    }
                }
                item {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.assistant_editor_page_section_generation),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        McaButton(style = McaButtonStyle.Outlined,
                            onClick = { presetPicker.launch(arrayOf("*/*")) },
                            enabled = !presetImporting,
                            // 2.0x font: keep the 40dp minimum, allow the button to grow.
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) {
                            if (presetImporting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                stringResource(
                                    if (presetImporting) R.string.assistant_editor_page_import_loading
                                    else R.string.assistant_editor_page_import_preset
                                )
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.assistant_editor_page_generation_overrides_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    McaButton(style = McaButtonStyle.Text, onClick = ::useModelPresetGenerationParams) {
                        Text(stringResource(R.string.assistant_editor_page_use_model_preset))
                    }
                    presetImportNotice?.let { notice ->
                        Text(
                            text = notice.text,
                            style = MaterialTheme.typography.bodySmall,
                            // 配色只认生产端下发的 tone 枚举，不解析已本地化的文案。
                            color = if (notice.tone == PresetImportTone.ERROR) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        )
                    }
                    Text(
                        stringResource(R.string.assistant_editor_page_preset_fields_supported),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        McaTextField(
                            value = temperatureText,
                            onValueChange = { temperatureText = it },
                            label = { Text(stringResource(R.string.assistant_editor_page_field_temperature)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        McaTextField(
                            value = topPText,
                            onValueChange = { topPText = it },
                            label = { Text("top_p") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    McaTextField(
                        value = nPredictText,
                        onValueChange = { nPredictText = it },
                        label = { Text(stringResource(R.string.assistant_editor_page_field_output_length)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    McaButton(style = McaButtonStyle.Text,onClick = { advancedSamplingExpanded = !advancedSamplingExpanded }) {
                        Text(
                            stringResource(
                                if (advancedSamplingExpanded) {
                                    R.string.assistant_editor_page_collapse_advanced_sampling
                                } else {
                                    R.string.assistant_editor_page_advanced_sampling
                                }
                            )
                        )
                    }
                    if (advancedSamplingExpanded) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            McaTextField(
                                value = topKText,
                                onValueChange = { topKText = it },
                                label = { Text("top_k") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            McaTextField(
                                value = minPText,
                                onValueChange = { minPText = it },
                                label = { Text("min_p") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            McaTextField(
                                value = repeatPenaltyText,
                                onValueChange = { repeatPenaltyText = it },
                                label = { Text(stringResource(R.string.assistant_editor_page_field_repeat_penalty)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            McaTextField(
                                value = presencePenaltyText,
                                onValueChange = { presencePenaltyText = it },
                                label = { Text("presence") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            McaTextField(
                                value = frequencyPenaltyText,
                                onValueChange = { frequencyPenaltyText = it },
                                label = { Text("frequency") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            McaTextField(
                                value = stopWordsText,
                                onValueChange = { stopWordsText = it.take(4096) },
                                label = {
                                    Text(stringResource(R.string.assistant_editor_page_field_stop_words))
                                },
                                placeholder = { Text("[\"<END>\", \"\\nUser:\"]") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ReasoningMode.entries.forEach { mode ->
                            McaChip(
                                selected = reasoningMode == mode,
                                onClick = { reasoningMode = mode },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.assistant_editor_page_generation_scope_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                item {
                    Text(
                        stringResource(R.string.assistant_editor_page_section_character_card),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                // i18n: 非 composable 回调，兜底名与副本名模板都取自资源。
                                val baseName = name.trim().ifBlank {
                                    assistant?.name ?: unnamedAssistantLabel
                                }
                                val copyName = context.getString(
                                    R.string.assistant_editor_page_copy_name_format,
                                    baseName
                                )
                                submitDraft(buildDraft(null, copyName), closeOnSuccess = false)
                            },
                            enabled = assistant != null,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.assistant_editor_page_copy_as_new))
                        }
                        McaButton(style = McaButtonStyle.Text,
                            onClick = { assistant?.id?.let(onDelete) },
                            enabled = assistant != null && assistant.id != "default",
                            modifier = Modifier.weight(1f)
                        ) {
                            val deletable = assistant != null && assistant.id != "default"
                            // Disabled delete inherits the Material3 disabled content colour
                            // instead of looking like the normal destructive action.
                            Text(
                                stringResource(R.string.assistant_editor_page_delete_assistant),
                                color = if (deletable) MaterialTheme.colorScheme.error else LocalContentColor.current
                            )
                        }
                    }
                }
            }
        }

        val dockShape = RoundedCornerShape(24.dp)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .mcaSoftGlass(dockShape, McaSoftGlassTier.Elevated, sampleBackdrop = false),
            color = MaterialTheme.colorScheme.surface,
            shape = dockShape,
            border = McaHairline.stroke()
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                saveError?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = onBack,
                        // 2.0x font: keep the 48dp minimum, allow the button to grow.
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.assistant_editor_page_cancel))
                    }
                    McaButton(style = McaButtonStyle.Primary,
                        onClick = { submitDraft(buildDraft(assistant?.id), closeOnSuccess = true) },
                        // Same 2.0x rule for the primary action.
                        modifier = Modifier.weight(1.45f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(stringResource(R.string.assistant_editor_page_save))
                    }
                }
            }
        }
        if (showMemoryManager && assistant != null) {
            AssistantMemoryManagerDialog(
                assistant = assistant,
                memories = memories,
                onDismiss = { showMemoryManager = false },
                onUpsert = onUpsertMemory,
                onDelete = onDeleteMemory
            )
        }
        if (modelPickerOpen) {
            McaDialog(
                onDismissRequest = { modelPickerOpen = false },
                title = {
                    Text(
                        stringResource(R.string.assistant_editor_page_model_picker_title),
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    // Cloud ids carry the choice prefix here; the save path strips it, exactly
                    // like the "绑定当前云端" chip that binds the chat page's active model.
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        items(modelChoices, key = { it.id }) { choice ->
                            val bound = defaultModelId == choice.id && defaultModelMode != "follow_current"
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        defaultModelMode = if (choice.cloud) "cloud" else "local"
                                        defaultModelId = choice.id
                                        modelPickerOpen = false
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        choice.displayName,
                                        fontWeight = if (bound) FontWeight.Bold else FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (bound) {
                                        Text(
                                            stringResource(R.string.assistant_editor_page_bound_now),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Text(
                                    listOfNotNull(choice.quant, choice.subtitle.takeIf { it.isNotBlank() })
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    McaButton(style = McaButtonStyle.Text, onClick = { modelPickerOpen = false }) {
                        Text(stringResource(R.string.assistant_editor_page_cancel))
                    }
                }
            )
        }
}
