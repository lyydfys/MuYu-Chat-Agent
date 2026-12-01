package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField

import androidx.compose.foundation.background
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import androidx.compose.ui.res.pluralStringResource

// P9/S12：从 ChatChromeScreens.kt 等值移出的文件库页面簇。
// 原样逐字迁移，未做行为改动；无新增提升（FileLibraryPage 原即 internal）。
private enum class FileLibraryFilter {
    ALL,
    TEXT,
    CODE,
    DATA
}

/**
 * 筛选 chip 的标签资源。
 *
 * 枚举常量本身不是 composable 作用域，取不到 `stringResource`，所以这里只把常量映射成
 * 资源 id；取字留在 [FileLibraryPage] 的 composable 作用域里做。分支判据是枚举常量，
 * 不是中文文案。
 */
private fun FileLibraryFilter.labelRes(): Int = when (this) {
    FileLibraryFilter.ALL -> R.string.chat_file_library_screens_filter_all
    FileLibraryFilter.TEXT -> R.string.chat_file_library_screens_filter_text
    FileLibraryFilter.CODE -> R.string.chat_file_library_screens_filter_code
    FileLibraryFilter.DATA -> R.string.chat_file_library_screens_filter_data
}

@Composable
internal fun FileLibraryPage(
    files: List<FileAssetUiItem>,
    onInsert: (String) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(FileLibraryFilter.ALL) }
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val libraryInputFieldColor =
        if (darkTheme || softGlass) MaterialTheme.colorScheme.surfaceVariant else McaInputField
    val filtered = remember(files, query, filter) {
        files.filter { file ->
            val queryMatched = query.isBlank() ||
                file.name.contains(query, ignoreCase = true) ||
                file.preview.contains(query, ignoreCase = true)
            queryMatched && file.matchesFilter(filter)
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        stringResource(R.string.chat_file_library_screens_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        pluralStringResource(R.plurals.chat_file_library_screens_indexed_count_p, files.size, files.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                McaIconButton(
                    onClick = onBack,
                    contentDescription = stringResource(
                        R.string.chat_file_library_screens_close_content_description
                    ),
                    glyphSize = McaIconSize.L,
                    tint = LocalContentColor.current
                ) {
                    Icon(McaIcons.Close, contentDescription = null, modifier = Modifier.size(McaIconSize.L))
                }
            }
            McaTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(stringResource(R.string.chat_file_library_screens_search_placeholder))
                },
                shape = RoundedCornerShape(20.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = libraryInputFieldColor,
                    unfocusedContainerColor = libraryInputFieldColor,
                    focusedBorderColor = mcaChatAccent().copy(alpha = 0.42f),
                    unfocusedBorderColor = Color.Transparent
                )
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                FileLibraryFilter.entries.forEach { item ->
                    // chip 的 label 是 composable lambda，这里可以取字；标签资源由 labelRes 决定。
                    McaChip(
                        selected = filter == item,
                        onClick = { filter = item },
                        label = { Text(stringResource(item.labelRes())) }
                    )
                }
            }
            if (filtered.isEmpty()) {
                val emptyShape = RoundedCornerShape(18.dp)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 22.dp)
                        .mcaSoftGlass(emptyShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
                    color = if (softGlass) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                    border = if (softGlass) McaHairline.stroke() else null,
                    shape = emptyShape
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            // 空态与无匹配是两个独立资源，按 files.isEmpty() 选择，不拼接。
                            stringResource(
                                if (files.isEmpty()) R.string.chat_file_library_screens_empty_title
                                else R.string.chat_file_library_screens_no_match_title
                            ),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            stringResource(
                                if (files.isEmpty()) R.string.chat_file_library_screens_empty_hint
                                else R.string.chat_file_library_screens_no_match_hint
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp)
                        .padding(bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered, key = { it.id }) { file ->
                        FileLibraryRow(
                            file = file,
                            onInsert = { onInsert(file.id) },
                            onDelete = { onDelete(file.id) }
                        )
                    }
                }
            }
        }
    }
@Composable
private fun FileLibraryRow(
    file: FileAssetUiItem,
    onInsert: () -> Unit,
    onDelete: () -> Unit
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val rowShape = RoundedCornerShape(18.dp)
    // i18n: 大小和时间由数据层给好；“ · ”只是分隔符，只有中文后缀「已截取」进资源。
    // stringResource 只能在这里的 composable 顶层取，元信息行再拼装。
    val truncatedSuffix = if (file.truncated) {
        " · " + stringResource(R.string.chat_file_library_screens_truncated)
    } else {
        ""
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(rowShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = if (softGlass) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
        border = if (softGlass) McaHairline.stroke() else null,
        shape = rowShape
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    color = if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else McaInputIconSurface,
                    shape = CircleShape
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            McaIcons.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.M),
                            tint = mcaChatAccent()
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        file.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${file.sizeText} · ${file.createdAtText}$truncatedSuffix",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                file.preview,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                McaButton(style = McaButtonStyle.Text,onClick = onDelete) {
                    Text(stringResource(R.string.chat_file_library_screens_delete))
                }
                McaButton(style = McaButtonStyle.Primary,onClick = onInsert) {
                    Text(stringResource(R.string.chat_file_library_screens_insert_into_chat))
                }
            }
        }
    }
}

private fun FileAssetUiItem.matchesFilter(filter: FileLibraryFilter): Boolean {
    if (filter == FileLibraryFilter.ALL) return true
    val lowerName = name.lowercase()
    val lowerMime = mimeType.lowercase()
    return when (filter) {
        FileLibraryFilter.ALL -> true
        FileLibraryFilter.TEXT -> lowerMime.startsWith("text/") &&
            !lowerName.endsWith(".kt") &&
            !lowerName.endsWith(".java") &&
            !lowerName.endsWith(".py") &&
            !lowerName.endsWith(".js") &&
            !lowerName.endsWith(".ts")
        FileLibraryFilter.CODE -> lowerMime.contains("code") ||
            lowerName.endsWith(".kt") ||
            lowerName.endsWith(".java") ||
            lowerName.endsWith(".py") ||
            lowerName.endsWith(".js") ||
            lowerName.endsWith(".ts")
        FileLibraryFilter.DATA -> lowerMime.contains("json") ||
            lowerMime.contains("xml") ||
            lowerName.endsWith(".json") ||
            lowerName.endsWith(".jsonl") ||
            lowerName.endsWith(".xml") ||
            lowerName.endsWith(".csv")
    }
}
