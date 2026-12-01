package com.muyuchat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * debug 专用：把设置页的「语音模型」卡片单独渲染出来，供真机肉眼验收。
 *
 * 为什么需要它：卡片的数据来自 `:app` 的 `OfflineSpeechStatus`，正常路径要先挂进设置页才能看到；
 * 而设置页的参数受 `MainActivity` 行数预算限制，接线要单独一轮。这个包装让"卡片长什么样、
 * 装了模型时行怎么变"可以先在真机上看清楚，不必等整页接线完成。
 *
 * 只在 `src/debug` 下存在，不进生产包；文案与 `:app` 的 `Copy` 保持同样的措辞，
 * 免得预览与实际界面说的不是一回事。
 */
@Composable
public fun SettingsSpeechModelsPreviewCard(
    state: SettingsSpeechModelsUiState,
    modifier: Modifier = Modifier,
    onDownload: (String) -> Unit = {},
    onDelete: (String) -> Unit = {}
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp)
    ) {
        SettingsSpeechModelsCard(
            state = state,
            title = "语音模型",
            emptyHint = "尚未安装任何离线模型，正在使用系统语音。",
            downloadLabel = "下载",
            deleteLabel = "删除",
            busyLabel = "下载中",
            onDownload = onDownload,
            onDelete = onDelete
        )
    }
}
