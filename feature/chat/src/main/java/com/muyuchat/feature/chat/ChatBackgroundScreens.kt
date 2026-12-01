package com.muyuchat.feature.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundScaleMode
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundState
import com.muyuchat.core.designsystem.mcaEnterReveal
import com.muyuchat.core.designsystem.mcaPressScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.math.roundToInt

// P9/S19：从 ChatChromeScreens.kt 等值移出的背景/设置页/新会话对话框/空态簇。
// 原样逐字迁移，未做行为改动；入口原即 internal，双向扫描按协议处理。
//
// A2：设置页（原 ChatBackgroundSettingsPage）与三个背景类型已搬到 core:designsystem
// （appearance/McaChatBackgroundSettingsPage.kt + McaChatBackgroundPreference.kt），因为它现在
// 属于「设置 → 外观」而不是应用菜单。这里只留聊天画布自己的渲染器；对话框与空态面板与背景无关，
// 原样留在这里。
@Composable
internal fun ChatBackground(
    state: McaChatBackgroundState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val decodedBitmap by produceState<Bitmap?>(initialValue = null, key1 = state.imageUri) {
        value = withContext(Dispatchers.IO) {
            val raw = state.imageUri?.trim().orEmpty()
            if (raw.isBlank()) return@withContext null
            decodeChatBackgroundBitmap(context, raw)
        }
    }
    val quantizedBlurRadius = state.blurRadius.coerceIn(0f, 32f).roundToInt()
    // Pre-blur the wallpaper off the main thread once per (bitmap, radius) pair instead of running
    // a live full-screen GPU blur pass on every scroll/streaming frame. Also works on Android < 12.
    val renderedBitmap by produceState<Bitmap?>(
        initialValue = decodedBitmap,
        key1 = decodedBitmap,
        key2 = quantizedBlurRadius
    ) {
        val source = decodedBitmap
        if (source == null || quantizedBlurRadius <= 0) {
            value = source
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            preBlurWallpaperBitmap(source, quantizedBlurRadius)
        }
    }
    val displayBitmap = renderedBitmap ?: decodedBitmap
    Box(modifier = modifier) {
        // `produceState` keeps the previous bitmap in its remembered state while the next image
        // decodes (a key change restarts the producer, it does not reset the value to null), so
        // this crossfade always starts from the picture still on screen: switching backgrounds
        // fades old to new instead of flashing the empty surface underneath.
        Crossfade(
            targetState = displayBitmap,
            animationSpec = McaMotion.fade(180),
            modifier = Modifier.fillMaxSize(),
            label = "chatBackgroundImage"
        ) { image ->
            if (image != null) {
                val imageBitmap = remember(image) { image.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    contentScale = when (state.scaleMode) {
                        McaChatBackgroundScaleMode.CROP -> ContentScale.Crop
                        McaChatBackgroundScaleMode.FIT -> ContentScale.Fit
                        McaChatBackgroundScaleMode.CENTER -> ContentScale.None
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // The scrim only exists over a picture, exactly as before; it is not faded because it is a
        // plain read of the current scrim slider, not part of the image swap.
        if (displayBitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = state.scrimAlpha.coerceIn(0f, 0.9f)))
            )
        }
    }
}

private const val PREBLUR_MAX_EDGE_PX = 420

private fun preBlurWallpaperBitmap(source: Bitmap, radiusDp: Int): Bitmap = runCatching {
    val maxEdge = maxOf(source.width, source.height).coerceAtLeast(1)
    val scale = if (maxEdge > PREBLUR_MAX_EDGE_PX) PREBLUR_MAX_EDGE_PX.toFloat() / maxEdge else 1f
    val w = (source.width * scale).roundToInt().coerceAtLeast(2)
    val h = (source.height * scale).roundToInt().coerceAtLeast(2)
    val scaled = Bitmap.createScaledBitmap(source, w, h, true)
    val working = if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) {
        scaled
    } else {
        scaled.copy(Bitmap.Config.ARGB_8888, true).also {
            if (scaled !== source) scaled.recycle()
        }
    }
    val pixels = IntArray(w * h)
    val scratch = IntArray(w * h)
    working.getPixels(pixels, 0, w, 0, 0, w, h)
    val r = (radiusDp * scale * 1.4f).roundToInt().coerceIn(1, 24)
    repeat(3) {
        boxBlurHorizontal(pixels, scratch, w, h, r)
        boxBlurVertical(scratch, pixels, w, h, r)
    }
    working.setPixels(pixels, 0, w, 0, 0, w, h)
    working
}.getOrDefault(source)

private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
    val div = radius * 2 + 1
    for (y in 0 until h) {
        val row = y * w
        var aSum = 0
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (dx in -radius..radius) {
            val p = src[row + dx.coerceIn(0, w - 1)]
            aSum += (p ushr 24) and 0xFF
            rSum += (p ushr 16) and 0xFF
            gSum += (p ushr 8) and 0xFF
            bSum += p and 0xFF
        }
        for (x in 0 until w) {
            dst[row + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
            val add = src[row + (x + radius + 1).coerceAtMost(w - 1)]
            val sub = src[row + (x - radius).coerceAtLeast(0)]
            aSum += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
            rSum += ((add ushr 16) and 0xFF) - ((sub ushr 16) and 0xFF)
            gSum += ((add ushr 8) and 0xFF) - ((sub ushr 8) and 0xFF)
            bSum += (add and 0xFF) - (sub and 0xFF)
        }
    }
}

private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
    val div = radius * 2 + 1
    for (x in 0 until w) {
        var aSum = 0
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (dy in -radius..radius) {
            val p = src[dy.coerceIn(0, h - 1) * w + x]
            aSum += (p ushr 24) and 0xFF
            rSum += (p ushr 16) and 0xFF
            gSum += (p ushr 8) and 0xFF
            bSum += p and 0xFF
        }
        for (y in 0 until h) {
            dst[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
            val add = src[(y + radius + 1).coerceAtMost(h - 1) * w + x]
            val sub = src[(y - radius).coerceAtLeast(0) * w + x]
            aSum += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
            rSum += ((add ushr 16) and 0xFF) - ((sub ushr 16) and 0xFF)
            gSum += ((add ushr 8) and 0xFF) - ((sub ushr 8) and 0xFF)
            bSum += (add and 0xFF) - (sub and 0xFF)
        }
    }
}

private fun decodeChatBackgroundBitmap(context: Context, rawUri: String): Bitmap? = runCatching {
    fun openStream(): InputStream? = when {
        rawUri.startsWith("content://") || rawUri.startsWith("android.resource://") || rawUri.startsWith("file://") ->
            context.contentResolver.openInputStream(Uri.parse(rawUri))
        else -> File(rawUri).inputStream()
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

    var sampleSize = 1
    while (bounds.outWidth / sampleSize > CHAT_BACKGROUND_MAX_DECODE_EDGE ||
        bounds.outHeight / sampleSize > CHAT_BACKGROUND_MAX_DECODE_EDGE
    ) {
        sampleSize *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    openStream()?.use { BitmapFactory.decodeStream(it, null, options) }
}.getOrNull()

@Composable
internal fun NewConversationAssistantDialog(
    assistants: List<AssistantUiItem>,
    history: List<ChatHistoryItem>,
    selectedAssistantId: String?,
    onSelectAssistant: (String) -> Unit,
    onResume: (String) -> Unit,
    onCreate: (String) -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit
) {
    val selected = assistants.firstOrNull { it.id == selectedAssistantId }
    val previous = history.filter { it.assistantId == selected?.id }
    // i18n: 对话框的标题、按钮与列表提示都落在 AlertDialog 的 composable lambda 里，
    // 这里先在 composable 顶层解析文案，lambda 内只引用取好的字符串。
    val dialogTitle = if (selected == null) {
        stringResource(R.string.chat_background_screens_pick_character_card)
    } else {
        selected.name
    }
    // 未选角色卡时按钮是取消，已选角色卡时是回到角色卡列表。
    val dismissLabel = if (selected == null) {
        stringResource(R.string.chat_background_screens_cancel)
    } else {
        stringResource(R.string.chat_background_screens_back_to_character_cards)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (selected == null) {
                    if (assistants.isEmpty()) Text(stringResource(R.string.chat_background_screens_no_character_cards))
                    assistants.sortedByDescending { it.selected }.forEach { assistant ->
                        val rowInteraction = remember { MutableInteractionSource() }
                        Surface(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .clickable(
                                    interactionSource = rowInteraction,
                                    indication = LocalIndication.current
                                ) { onSelectAssistant(assistant.id) }
                                .mcaPressScale(rowInteraction),
                            color = Color.Transparent,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AssistantAvatar(assistant.name, assistant.avatar, selected = assistant.selected)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(assistant.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (assistant.tag.isNotBlank()) {
                                        Text(
                                            assistant.tag,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Text(stringResource(R.string.chat_background_screens_resume_existing_chat), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    previous.forEach { item ->
                        val rowInteraction = remember { MutableInteractionSource() }
                        Surface(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .clickable(
                                    interactionSource = rowInteraction,
                                    indication = LocalIndication.current
                                ) { onResume(item.id) }
                                .mcaPressScale(rowInteraction),
                            color = if (item.selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(item.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    item.summary.ifBlank { item.updatedAtText },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (selected != null) {
                McaButton(style = McaButtonStyle.Text,onClick = { onCreate(selected.id) }) { Text(stringResource(R.string.chat_background_screens_create_new_chat)) }
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = if (selected == null) onDismiss else onBack) {
                Text(dismissLabel)
            }
        }
    )
}

@Composable
internal fun EmptyChatPanel(
    modelName: String?,
    showSetup: Boolean = false,
    onChooseModel: () -> Unit = {},
    onImportModel: () -> Unit = {},
    onOpenQuickStart: () -> Unit = {}
) {
    // i18n: 空态文案与三条起步按钮的文字都在按钮的 content lambda 里；
    // 参数默认值、事件回调都不是 composable 作用域，所以统一在这里取好再引用。
    val emptyHint = stringResource(R.string.chat_background_screens_empty_hint)
    val chooseModelLabel = stringResource(R.string.chat_background_screens_choose_recommended_model)
    val importModelLabel = stringResource(R.string.chat_background_screens_import_existing_model)
    val quickStartLabel = stringResource(R.string.chat_background_screens_quick_start_hint)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .mcaEnterReveal()
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                McaLogoMark(size = 28.dp, cornerRadius = 9.dp)
                Text("MCA", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            Text(
                displayModelName(modelName) ?: emptyHint,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium
            )

            if (modelName == null && showSetup) {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = onChooseModel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(chooseModelLabel)
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onImportModel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(importModelLabel)
                }
                McaButton(style = McaButtonStyle.Text,
                    onClick = onOpenQuickStart,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(quickStartLabel)
                }
            }
        }
    }
}

internal fun displayModelName(value: String?): String? =
    value?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.removeModelSuffix()

// P9/S14: private→internal（跨区入口：迁移的模型切换复合区引用）
internal fun formatModelBytes(bytes: Long): String? {
    if (bytes <= 0L) return null
    val gb = bytes / 1024.0 / 1024.0 / 1024.0
    return if (gb >= 1.0) {
        "%.1f GB".format(gb)
    } else {
        "%.0f MB".format(bytes / 1024.0 / 1024.0)
    }
}

private fun String.removeModelSuffix(): String =
    removeSuffix(".gguf")
        .removeSuffix(".GGUF")
        .removeSuffix(".mnn")
        .removeSuffix(".MNN")
        .removeSuffix("-GGUF")
        .removeSuffix("_GGUF")
        .removeSuffix("-MNN")
        .removeSuffix("_MNN")
