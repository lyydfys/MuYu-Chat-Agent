@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import com.muyuchat.core.designsystem.*

import com.muyuchat.core.designsystem.mcaGlassCardBorder
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest

@Composable
internal fun ModelImportProgressCard(
    task: ModelImportTaskUi,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    // stringResource 在 composable 顶层解析：McaButton 的 content lambda 与
    // if / else 分支里都不能直接取资源。
    val pauseImportLabel = stringResource(R.string.model_hub_shared_components_pause_import)
    val resumeOrRetryImportLabel = stringResource(R.string.model_hub_shared_components_resume_or_retry_import)
    val importResumeHint = stringResource(R.string.model_hub_shared_components_import_resume_hint)
    CardBox(modifier = modifier) {
        Text(task.message, style = MaterialTheme.typography.bodyMedium)
        task.file?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        if (task.active) {
            if (task.totalBytes > 0) {
                LinearProgressIndicator(progress = { (task.bytes.toDouble() / task.totalBytes).coerceIn(0.0, 1.0).toFloat() }, modifier = Modifier.fillMaxWidth())
            } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (task.active || task.resumable) {
            McaButton(style = McaButtonStyle.Text, onClick = { if (task.active) onPause(task.id) else onResume(task.id) }) {
                Text(if (task.active) pauseImportLabel else resumeOrRetryImportLabel)
            }
            Text(importResumeHint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun StatusMessageCard(message: String, isError: Boolean = false) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val background = when {
        isError && softGlass -> MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.72f else 0.86f)
        isError -> MaterialTheme.colorScheme.errorContainer
        softGlass -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.52f else 0.66f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val foreground = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
    val shape = if (softGlass) McaShape.Field else RoundedCornerShape(12.dp)
    val border = if (softGlass) {
        BorderStroke(
            0.75.dp,
            if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.28f)
            else if (isDark) MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
            else Color.White.copy(alpha = 0.80f)
        )
    } else {
        null
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(shape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = background,
        shape = shape,
        border = border
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = foreground,
            lineHeight = 18.sp
        )
    }
}

// 下面六个输入框占位符原本是非 composable 纯函数，函数体里不能取资源。唯一调用点是
// CloudModelsSection.kt 里 McaTextField 的 placeholder lambda（composable 作用域），
// 所以改成 @Composable 返回值，调用点写法完全不变，也没有波及其他 .kt。
// 分支判据是协议常量（ANTHROPIC、OPENAI_RESPONSES、DASHSCOPE_IMAGE、CUSTOM_PATH），
// 只用来选资源，不翻译。纯技术路径（DASHSCOPE 生图路径、默认 images/generations）
// 在任何语言下都相同，继续留在代码里，不进资源。
@Composable
internal fun chatBaseUrlPlaceholder(format: String): String =
    when (format) {
        "ANTHROPIC" -> stringResource(R.string.model_hub_shared_components_chat_base_url_placeholder_anthropic)
        "OPENAI_RESPONSES" -> stringResource(R.string.model_hub_shared_components_chat_base_url_placeholder_openai_responses)
        else -> stringResource(R.string.model_hub_shared_components_chat_base_url_placeholder_default)
    }

@Composable
internal fun chatModelPlaceholder(format: String): String =
    when (format) {
        "ANTHROPIC" -> stringResource(R.string.model_hub_shared_components_chat_model_placeholder_anthropic)
        else -> stringResource(R.string.model_hub_shared_components_chat_model_placeholder_default)
    }

@Composable
internal fun imageBaseUrlPlaceholder(format: String): String =
    when (format) {
        "DASHSCOPE_IMAGE" -> stringResource(R.string.model_hub_shared_components_image_base_url_placeholder_dashscope)
        "SD_WEBUI" -> stringResource(R.string.model_hub_shared_components_image_base_url_placeholder_sd_webui)
        "CUSTOM_PATH" -> stringResource(R.string.model_hub_shared_components_image_base_url_placeholder_custom_path)
        else -> stringResource(R.string.model_hub_shared_components_image_base_url_placeholder_default)
    }

@Composable
internal fun imageEndpointPlaceholder(format: String): String =
    when (format) {
        "DASHSCOPE_IMAGE" -> "api/v1/services/aigc/multimodal-generation/generation"
        "SD_WEBUI" -> "sdapi/v1/txt2img"
        "CUSTOM_PATH" -> stringResource(R.string.model_hub_shared_components_image_endpoint_placeholder_custom_path)
        else -> "images/generations"
    }

@Composable
internal fun imageModelPlaceholder(format: String): String =
    when (format) {
        "DASHSCOPE_IMAGE" -> stringResource(R.string.model_hub_shared_components_image_model_placeholder_dashscope)
        "SD_WEBUI" -> stringResource(R.string.model_hub_shared_components_image_model_placeholder_sd_webui)
        else -> stringResource(R.string.model_hub_shared_components_image_model_placeholder_default)
    }

@Composable
internal fun imageSizePlaceholder(format: String): String =
    when (format) {
        "DASHSCOPE_IMAGE" -> stringResource(R.string.model_hub_shared_components_image_size_placeholder_dashscope)
        "SD_WEBUI" -> stringResource(R.string.model_hub_shared_components_image_size_placeholder_sd_webui)
        else -> stringResource(R.string.model_hub_shared_components_image_size_placeholder_default)
    }

@Composable
internal fun EmptyCard(title: String, body: String) {
    CardBox {
        Text(title, fontWeight = FontWeight.Bold)
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CardBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val cardShape = if (softGlass) McaShape.Card else RoundedCornerShape(18.dp)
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
    Card(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(cardShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = if (softGlass) 0.dp else 0.5.dp),
        border = border,
        shape = cardShape
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

internal fun formatBytes(bytes: Long): String {
    val gb = bytes / 1024.0 / 1024.0 / 1024.0
    val mb = bytes / 1024.0 / 1024.0
    return if (gb >= 1.0) "%.2f GB".format(gb) else "%.1f MB".format(mb)
}

internal fun shortName(value: String): String =
    value.substringAfterLast('/')
        .substringAfterLast('\\')
        .removeSuffix(".gguf")
        .removeSuffix(".mnn")
        .let { if (it.length > 36) it.take(33) + "..." else it }

// 本地识图状态说明与来源标签原先都是非 composable 纯函数，函数体里不能取资源。
// 它们的唯一调用点在本模块 LocalModelsSection.kt 的本地模型卡片里（composable 作用域），
// 因此改成 @Composable 并按分支直接取资源；调用点写法不变，也没有改动别的 .kt。
// 带变量的一句用位置占位符 %1$s 传入 mmproj 文件名。
@Composable
internal fun localVisionStatusText(model: ModelManifest, isLoaded: Boolean): String {
    val projectorFileName = model.visionProjectorFileName ?: "mmproj"
    return when {
        model.runtime == ChatModelRuntime.MNN ->
            if (isLoaded) {
                stringResource(R.string.model_hub_shared_components_local_vision_mnn_loaded)
            } else {
                stringResource(R.string.model_hub_shared_components_local_vision_mnn_not_loaded)
            }
        model.hasVisionProjector && isLoaded ->
            stringResource(R.string.model_hub_shared_components_local_vision_projector_loaded, projectorFileName)
        model.hasVisionProjector ->
            stringResource(R.string.model_hub_shared_components_local_vision_projector_not_loaded, projectorFileName)
        else -> stringResource(R.string.model_hub_shared_components_local_vision_text_only)
    }
}

// 来源标签同样在 composable 卡片里取用；魔塔 / 本地 / 本机 是可翻译的用户可见标签，
// 只有产品名 Hugging Face 按既有约定保持原样、留在代码里。
@Composable
internal fun sourceLabel(value: String): String = when (value.lowercase()) {
    "modelscope" -> stringResource(R.string.model_hub_shared_components_source_label_modelscope)
    "hugging_face", "huggingface", "hugging-face" -> "Hugging Face"
    "local" -> stringResource(R.string.model_hub_shared_components_source_label_local)
    else -> stringResource(R.string.model_hub_shared_components_source_label_device)
}

internal fun totalRamGb(bytes: Long): Double = bytes / 1024.0 / 1024.0 / 1024.0

@Composable
internal fun ModelStoragePath(path: String) {
    if (path.isBlank()) return
    var expanded by rememberSaveable(path) { mutableStateOf(false) }
    val showStoragePathLabel = stringResource(R.string.model_hub_shared_components_show_storage_path)
    val collapseStoragePathLabel = stringResource(R.string.model_hub_shared_components_collapse_storage_path)
    McaButton(style = McaButtonStyle.Text, onClick = { expanded = !expanded }) { Text(if (expanded) collapseStoragePathLabel else showStoragePathLabel) }
    AnimatedVisibility(
        visible = expanded,
        enter = fadeIn(animationSpec = McaMotion.fade()) +
            expandVertically(animationSpec = McaMotion.sizeChangePx),
        exit = fadeOut(animationSpec = McaMotion.fade()) +
            shrinkVertically(animationSpec = McaMotion.sizeChangePx)
    ) {
        SelectionContainer {
            Text(path, style = MaterialTheme.typography.bodySmall)
        }
    }
}
