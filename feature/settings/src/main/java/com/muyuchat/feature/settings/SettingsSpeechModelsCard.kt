package com.muyuchat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaTabularNumbers

/**
 * 设置页「语音」卡片的数据形状。
 *
 * 刻意保持**极简且与设计系统无关**：模型清单、已装体积、当前生效引擎都由 `:app` 的
 * `OfflineSpeechStatus` 投影后传进来，本模块只负责排版，不判断机型、不读文件、不发起下载。
 * 文案也由宿主传入，确保这个模块不新增长期难以维护的中文字面量集合。
 */
data class SettingsSpeechModelRowState(
    val id: String,
    val title: String,
    val sizeText: String,
    val installed: Boolean
)

/**
 * 一个可选档位（FAST / ACCURATE 之类）。
 *
 * [id] 是宿主持有的稳定标识（当前是 `SpeechAsrTier.wireName`）：本模块不解析它、不持久化它，
 * 只把它原样回报给 [SettingsSpeechModelsCard] 的 `onSelectTier`。设置模块因此不依赖
 * `core:modelstore`，也不会自己决定“哪个档位该对应哪个模型”。
 */
data class SettingsSpeechTierOptionUiState(
    val id: String,
    val label: String,
    val selected: Boolean
)

/**
 * 一个可选音色（Kokoro `sid` 的展示项）。
 *
 * [id] 是宿主持有的稳定标识（当前是十进制 `sid` 字符串）：本模块不解析、不持久化，只把它原样
 * 回报给 [SettingsSpeechModelsCard] 的 `onSelectVoice`。标签是官方音色名（`zf_001`、`zm_009`…）
 * 或宿主给的可读名称，由 `:app` 投影时填好。
 */
data class SettingsSpeechVoiceOptionUiState(
    val id: String,
    val label: String,
    val selected: Boolean
)

/** 一个语言分组的音色列表（中文女声 / 中文男声 / 英文女声 / …）；空分组不会被投影出来。 */
data class SettingsSpeechVoiceGroupUiState(
    val label: String,
    val voices: List<SettingsSpeechVoiceOptionUiState>
)

/**
 * 一个可选的识别语言（自动 / 中文 / English 等）。
 *
 * [id] 是宿主持有的稳定标识（当前是 `SpeechLanguage.wireName`）：本模块不解析它、不持久化它，
 * 只把它原样回报给 [SettingsSpeechModelsCard] 的 `onSelectLanguage`。标签由 `:app` 投影时填好，
 * 设置模块只画 chip、不加中文字面量。
 */
data class SettingsSpeechLanguageOptionUiState(
    val id: String,
    val label: String,
    val selected: Boolean
)

data class SettingsSpeechModelsUiState(
    val rows: List<SettingsSpeechModelRowState> = emptyList(),
    /** 当前真正生效的引擎描述，例如“系统语音 / 离线 SenseVoice”。 */
    val activeEngineText: String = "",
    /** 档位未生效时的提示；null 表示无需提示。 */
    val tierWarningText: String? = null,
    val busyModelId: String? = null,
    /** 下载进度百分比（0..100）；null 表示未知（解包阶段 / 尚未收到进度），此时显示“下载中”。 */
    val busyProgressPercent: Int? = null,
    /** 当前持久化的档位标识（宿主的 `wireName`）；空串表示宿主未提供档位选择。 */
    val selectedTier: String = "",
    /** 可切换档位及其标签；空列表表示界面不出现档位控件（未接线时与现状一致）。 */
    val tierOptions: List<SettingsSpeechTierOptionUiState> = emptyList(),
    /** 音色区标题（由宿主传入）；空串或 [voiceGroups] 为空时不出现音色区。 */
    val voiceTitle: String = "",
    /** 当前音色的一句话描述（例如「中文女声 zf_001」）；空串表示不显示。 */
    val currentVoiceText: String = "",
    /** 试听按钮文字（由宿主传入）；空串表示不出现按钮。 */
    val voicePreviewLabel: String = "",
    /** 试听是否可用；false 时连按钮都不显示，避免一个点了没反应的控件。 */
    val voicePreviewEnabled: Boolean = false,
    /** 按语言分组的音色；非空才出现音色区（Kokoro 未安装时宿主投影为空）。 */
    val voiceGroups: List<SettingsSpeechVoiceGroupUiState> = emptyList(),
    /** 识别语言区标题（由宿主传入）；空串或 [languageOptions] 为空时不出现语言区。 */
    val languageTitle: String = "",
    /** 当前持久化的语言标识（宿主的 `wireName`）；空串表示宿主未提供语言选择。 */
    val selectedLanguage: String = "",
    /** 可切换的识别语言；空列表表示界面不出现语言 chip（宿主未接线或未安装离线模型）。 */
    val languageOptions: List<SettingsSpeechLanguageOptionUiState> = emptyList(),
    /** 当前生效语言的一句话（例如当前语言：中文 / 跟随系统）；空串表示不显示。 */
    val currentLanguageText: String = ""
)

/**
 * 「语音模型」卡片。
 *
 * 只渲染 [SettingsSpeechModelsUiState] 并上报动作；一个模型都没装时显示 [emptyHint]，
 * 让“正在用系统语音”这件事是可见的，而不是靠用户猜。
 *
 * 档位切换（[SettingsSpeechModelsUiState.tierOptions]）只在宿主提供了选项时出现；标签由宿主传入，
 * 选中态由宿主投影，本模块只上报被点的 [SettingsSpeechTierOptionUiState.id]。下载进行中禁用切换，
 * 避免“正在装 A 档、界面已切到 B 档”的中间态。
 *
 * 音色选择区（[SettingsSpeechModelsUiState.voiceGroups]）同理：Kokoro 未安装时宿主投影为空列表，
 * 卡片连标题都不出现；分组标题、当前音色描述、试听按钮文字全部由 `:app` 传入，本模块不加中文
 * 字面量。下载进行中禁用音色切换与试听，避免“装模型的同时切音色”的中间态。
 */
/**
 * Threshold above which a multi-voice catalog (such as Kokoro's 103 voices) starts folded inside an
 * expandable inline drawer so opening the runtime page does not flood the viewport with chip rows.
 */
internal const val VOICE_CATALOG_AUTO_COLLAPSE_THRESHOLD: Int = 12

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSpeechModelsCard(
    state: SettingsSpeechModelsUiState,
    title: String,
    emptyHint: String,
    downloadLabel: String,
    deleteLabel: String,
    busyLabel: String,
    modifier: Modifier = Modifier,
    onDownload: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSelectTier: (String) -> Unit = {},
    /** 识别语言切换意图；id 是宿主持有的稳定标识（当前是 `SpeechLanguage.wireName`），本模块只转发。 */
    onSelectLanguage: (String) -> Unit = {},
    /** 音色切换意图；id 是宿主持有的稳定标识（当前是十进制 sid），本模块只转发。 */
    onSelectVoice: (String) -> Unit = {},
    /** 用生产朗读端试听当前音色；只在 [SettingsSpeechModelsUiState.voicePreviewEnabled] 时渲染按钮。 */
    onPreviewVoice: () -> Unit = {}
) {
    val hasInstalledModel = state.rows.any { it.installed }
    RuntimeSurfaceCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RuntimeIconPlate(
                icon = McaIcons.Mic,
                tone = if (hasInstalledModel) RuntimeTone.ONLINE else RuntimeTone.ACCENT
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                state.activeEngineText.takeIf { it.isNotBlank() }?.let { active ->
                    Text(
                        text = active,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (state.rows.isEmpty()) {
            Text(
                text = emptyHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (state.tierOptions.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                state.tierOptions.forEach { option ->
                    McaChip(
                        selected = option.selected,
                        enabled = state.busyModelId == null,
                        onClick = { onSelectTier(option.id) },
                        label = { Text(option.label) }
                    )
                }
            }
        }
        state.tierWarningText?.let { warning ->
            Text(
                text = warning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (state.rows.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.rows.forEach { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
                                RoundedCornerShape(12.dp)
                            )
                            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = row.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = row.sizeText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (state.busyModelId == row.id) {
                            val busyProgressPercent = state.busyProgressPercent
                            Text(
                                // 有百分比就显示百分比（复用既有资源），没有就是“下载中”；解包阶段不谎报进度。
                                text = if (busyProgressPercent != null) {
                                    stringResource(R.string.settings_runtime_screen_download_progress, busyProgressPercent)
                                } else {
                                    busyLabel
                                },
                                style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        } else if (row.installed) {
                            McaButton(
                                style = McaButtonStyle.Text,
                                onClick = { onDelete(row.id) }
                            ) { Text(deleteLabel) }
                        } else {
                            McaButton(
                                style = McaButtonStyle.Text,
                                onClick = { onDownload(row.id) }
                            ) { Text(downloadLabel) }
                        }
                    }
                }
            }
        }
        // 识别语言区：紧邻音色区渲染（同一个语音卡片底部），但可见性只取决于宿主是否给了
        // chip 列表——只装了 ASR 模型、没装 Kokoro 时语言选择仍然要在。
        if (state.languageOptions.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            if (state.languageTitle.isNotBlank()) {
                Text(
                    text = state.languageTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            // 语言选项是宿主给的列表，数量不固定（当前 6 个：自动/中文/English/日本語/한국어/粵語）。
            // 用 FlowRow 而不是 Row：单行放不下时自动换行，避免 chip 被裁切或溢出；大字体下
            // 更是必然换行。与上面音色分组同一套排列口径，文案仍全部由宿主传入。
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                state.languageOptions.forEach { option ->
                    McaChip(
                        selected = option.selected,
                        enabled = state.busyModelId == null,
                        onClick = { onSelectLanguage(option.id) },
                        label = { Text(option.label) }
                    )
                }
            }
            if (state.currentLanguageText.isNotBlank()) {
                Text(
                    text = state.currentLanguageText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (state.voiceGroups.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            val totalVoices = state.voiceGroups.sumOf { it.voices.size }
            val collapsibleCatalog = totalVoices > VOICE_CATALOG_AUTO_COLLAPSE_THRESHOLD
            var catalogExpanded by rememberSaveable(collapsibleCatalog) {
                mutableStateOf(!collapsibleCatalog)
            }
            if (collapsibleCatalog) {
                if (state.voicePreviewEnabled && state.voicePreviewLabel.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            enabled = state.busyModelId == null,
                            onClick = onPreviewVoice
                        ) { Text(state.voicePreviewLabel) }
                    }
                }
                ExpandableSettingsInlineSection(
                    title = state.voiceTitle,
                    summary = state.currentVoiceText,
                    expanded = catalogExpanded,
                    onExpandedChange = { catalogExpanded = it }
                ) {
                    SpeechVoiceGroupChips(
                        groups = state.voiceGroups,
                        enabled = state.busyModelId == null,
                        onSelectVoice = onSelectVoice
                    )
                }
            } else {
                if (state.voiceTitle.isNotBlank()) {
                    Text(
                        text = state.voiceTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.currentVoiceText.isNotBlank()) {
                        Text(
                            text = state.currentVoiceText,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (state.voicePreviewEnabled && state.voicePreviewLabel.isNotBlank()) {
                        McaButton(
                            style = McaButtonStyle.Text,
                            enabled = state.busyModelId == null,
                            onClick = onPreviewVoice
                        ) { Text(state.voicePreviewLabel) }
                    }
                }
                SpeechVoiceGroupChips(
                    groups = state.voiceGroups,
                    enabled = state.busyModelId == null,
                    onSelectVoice = onSelectVoice
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeechVoiceGroupChips(
    groups: List<SettingsSpeechVoiceGroupUiState>,
    enabled: Boolean,
    onSelectVoice: (String) -> Unit
) {
    // 分组标题来自宿主文案；空分组不会被投影出来，所以这里不需要额外判空。
    groups.forEach { group ->
        Text(
            text = group.label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            group.voices.forEach { voice ->
                McaChip(
                    selected = voice.selected,
                    enabled = enabled,
                    onClick = { onSelectVoice(voice.id) },
                    label = { Text(voice.label) }
                )
            }
        }
    }
}


