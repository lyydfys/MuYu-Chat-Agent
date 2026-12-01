package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaIcons

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaIconSize

internal enum class InferenceSource(
    @StringRes private val titleRes: Int,
    @StringRes private val subtitleRes: Int
) {
    LOCAL(
        R.string.model_switcher_source_menu_local_title,
        R.string.model_switcher_source_menu_local_subtitle
    ),
    CLOUD(
        R.string.model_switcher_source_menu_cloud_title,
        R.string.model_switcher_source_menu_cloud_subtitle
    );

    /**
     * 来源标题在 composition 里解析。枚举项在 composition 之外构造，不能直接调用
     * stringResource，所以结构里只存资源 id；调用点写法（source.title）保持不变。
     * 文案见 values 与 values-en 的 strings_chat_model_switcher_source_menu.xml。
     */
    val title: String
        @Composable
        @ReadOnlyComposable
        get() = stringResource(titleRes)

    /** 来源副标题，解析方式同 [title]；当前 UI 未直接展示，保留以维持原有数据结构。 */
    val subtitle: String
        @Composable
        @ReadOnlyComposable
        get() = stringResource(subtitleRes)
}

@Composable
internal fun InferenceSourceMenuRow(
    source: InferenceSource,
    selected: Boolean,
    expanded: Boolean,
    count: Int,
    onClick: () -> Unit
) {
    val selectedColor = if (LocalMcaDarkTheme.current) MaterialTheme.colorScheme.primary else Color(0xFF1A73E8)
    // 标题在 composable 顶层解析，不在下面的 lambda 里调用 stringResource。
    val titleLabel = source.title
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) -90f else 0f,
        animationSpec = McaMotion.press,
        label = "inferenceSourceChevronRotation"
    )
    CapsuleMenuRow(
        leading = {
            if (selected) {
                Icon(McaIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(McaIconSize.Optical.Menu))
            } else if (source == InferenceSource.CLOUD) {
                Icon(McaIcons.NetworkWifi, contentDescription = null, tint = selectedColor, modifier = Modifier.size(McaIconSize.Optical.Menu))
            } else {
                McaLogoMark(size = 22.dp, cornerRadius = 7.dp)
            }
        },
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = titleLabel,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 19.sp),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = McaIcons.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .graphicsLayer { rotationZ = chevronRotation }
                    .size(McaIconSize.S)
            )
        }
    }
}

@Composable
internal fun ModelSourceInlineCapsule(
    source: InferenceSource,
    models: List<ChatModelChoice>,
    isGenerating: Boolean,
    onLoadModel: (String) -> Unit,
    onModelBackendChange: (String, String) -> Unit,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier
) {
    val darkTheme = LocalMcaDarkTheme.current
    // 文案都在 composable 顶层解析：下面的 if 分支与 ReasoningModePill 的参数不在可调用
    // stringResource 的位置（事件/参数表达式里也只引用已解析的 val）。
    val sourceTitle = source.title
    val emptyLocalText = stringResource(R.string.model_switcher_source_menu_empty_local)
    val emptyCloudText = stringResource(R.string.model_switcher_source_menu_empty_cloud)
    val manageModelsLabel = stringResource(R.string.model_switcher_source_menu_manage_models)
    Surface(
        modifier = modifier,
        color = if (darkTheme) MaterialTheme.colorScheme.surface else Color.White,
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        shadowElevation = 14.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Text(
                text = sourceTitle,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                color = if (darkTheme) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF80868B),
                fontWeight = FontWeight.Medium
            )
            if (models.isEmpty()) {
                Text(
                    text = if (source == InferenceSource.CLOUD) emptyCloudText else emptyLocalText,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                    color = if (darkTheme) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF9AA0A6)
                )
                ReasoningModePill(
                    label = manageModelsLabel,
                    selected = false,
                    onClick = onOpenModels
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    models.forEach { model ->
                        ModelChoicePill(
                            model = model,
                            enabled = !isGenerating || model.loaded,
                            onClick = {
                                if (!model.loaded) onLoadModel(model.id)
                            },
                            onBackendChange = onModelBackendChange
                        )
                    }
                }
            }
        }
    }
}
