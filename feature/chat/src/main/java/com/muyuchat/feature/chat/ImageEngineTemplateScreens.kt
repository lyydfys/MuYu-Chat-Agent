package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaIconSize

// P9/S21：从 ImageWorkspaceScreens.kt 等值移出的引擎/模板簇。
// 原样逐字迁移，未做行为改动；4 个跨区入口按协议提升 internal。
private enum class ImageEngineSource(
    @StringRes private val titleRes: Int,
    @StringRes private val summaryRes: Int
) {
    LOCAL(
        R.string.image_engine_template_screens_source_local,
        R.string.image_engine_template_screens_source_local_summary
    ),
    CLOUD(
        R.string.image_engine_template_screens_source_cloud,
        R.string.image_engine_template_screens_source_cloud_summary
    );

    /**
     * 来源名称在 composition 里解析。枚举项在 composition 之外构造，不能直接调用
     * stringResource，所以结构里只存资源 id；调用点写法（source.title）保持不变。
     * 文案见 values 与 values-en 的 strings_chat_image_engine_template_screens.xml。
     */
    val title: String
        @Composable
        @ReadOnlyComposable
        get() = stringResource(titleRes)

    /** 来源副标题，解析方式同 [title]；当前 UI 未直接展示，保留以维持原有数据结构。 */
    val summary: String
        @Composable
        @ReadOnlyComposable
        get() = stringResource(summaryRes)
}

@Composable
// P9/S21: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageEngineSwitcher(
    models: List<ChatModelChoice>,
    selectedModelId: String?,
    selectedModelName: String?,
    selectedModelIsCloud: Boolean,
    enabled: Boolean = true,
    loading: Boolean = false,
    onSelectModel: (String) -> Unit
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val chipColor = if (darkTheme || softGlass) MaterialTheme.colorScheme.surface else Color(0xFFF4F6F9)
    val modelChipColor = if (darkTheme || softGlass) MaterialTheme.colorScheme.surface else Color.White
    val chipBorder = McaHairline.stroke(alpha = if (darkTheme) 0.66f else if (softGlass) 0.34f else 0.56f)
    val chipTextColor = if (darkTheme || softGlass) MaterialTheme.colorScheme.onSurface else Color(0xFF202124)
    val chipMutedColor = if (darkTheme || softGlass) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF5F6368)
    var sourceMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var modelMenuSource by rememberSaveable { mutableStateOf<ImageEngineSource?>(null) }
    val selectedSource = if (selectedModelIsCloud) ImageEngineSource.CLOUD else ImageEngineSource.LOCAL
    val modelPlaceholder = stringResource(R.string.image_engine_template_screens_model_placeholder)
    val localModels = models.filterNot { it.cloud }
    val cloudModels = models.filter { it.cloud }
    LaunchedEffect(enabled) {
        if (!enabled) {
            sourceMenuExpanded = false
            modelMenuSource = null
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            Surface(
                onClick = { sourceMenuExpanded = true },
                enabled = enabled,
                modifier = Modifier.mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
                color = chipColor,
                shape = CircleShape,
                border = chipBorder,
                shadowElevation = if (softGlass) 0.dp else 1.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        McaIcons.Image,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.Xs),
                        tint = if (selectedSource == ImageEngineSource.LOCAL) MaterialTheme.colorScheme.primary else chipTextColor
                    )
                    Text(
                        selectedSource.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = chipTextColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    Icon(McaIcons.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(McaIconSize.Xs), tint = chipMutedColor)
                }
            }
            DropdownMenu(
                expanded = enabled && sourceMenuExpanded,
                onDismissRequest = { sourceMenuExpanded = false }
            ) {
                ImageEngineSource.entries.forEach { source ->
                    DropdownMenuItem(
                        text = {
                            Text(source.title, fontWeight = FontWeight.Bold)
                        },
                        onClick = {
                            sourceMenuExpanded = false
                            modelMenuSource = source
                        }
                    )
                }
            }
        }

        val source = modelMenuSource ?: selectedSource
        val sourceModels = if (source == ImageEngineSource.CLOUD) cloudModels else localModels
        Box(modifier = Modifier.weight(1f)) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("image.model.selector")
                        .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
                    onClick = { modelMenuSource = source },
                    enabled = enabled,
                    color = modelChipColor,
                    shape = CircleShape,
                    border = chipBorder,
                    shadowElevation = if (softGlass) 0.dp else 1.5.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            if (source == selectedSource) {
                                selectedModelName?.let(::compactImageModelPillLabel) ?: modelPlaceholder
                            } else {
                                source.title
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = chipTextColor,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(McaIcons.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(McaIconSize.Xs), tint = chipMutedColor)
                    }
                }
                DropdownMenu(
                    expanded = enabled && modelMenuSource == source,
                    onDismissRequest = { modelMenuSource = null },
                    modifier = Modifier
                        .widthIn(min = 220.dp, max = 320.dp)
                        .heightIn(max = 360.dp)
                ) {
                    if (sourceModels.isEmpty()) {
                        // 空态只传递与语言无关的资源 id，字面量在 composition 边缘由 stringResource 解析。
                        val emptyStateRes = imageEngineMenuEmptyTextRes(
                            isCloud = source == ImageEngineSource.CLOUD,
                            loading = loading
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(emptyStateRes)) },
                            onClick = { modelMenuSource = null }
                        )
                    } else {
                        sourceModels.forEach { model ->
                            val isSelected = model.id == selectedModelId
                            DropdownMenuItem(
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            McaIcons.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(McaIconSize.S)
                                        )
                                    }
                                } else null,
                                text = {
                                    Column {
                                        Text(model.displayName, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            listOfNotNull(model.quant, model.subtitle.takeIf { it.isNotBlank() }).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                onClick = {
                                    onSelectModel(model.id)
                                    modelMenuSource = null
                                }
                            )
                        }
                    }
                }
        }
    }
}

/**
 * B45/S2: three-state empty text; only the local source can be "still loading".
 *
 * 返回字符串资源 id 而不是文案：本函数不是 @Composable，拿不到 composition 上下文调用
 * stringResource，所以把与语言无关的资源 id 作为信号交给调用点在 composition 里解析
 * （`Text(stringResource(imageEngineMenuEmptyTextRes(...)))`）。文案本身在
 * values / values-en 的 strings_chat_image_engine_template_screens.xml 里，英文界面不再显示中文。
 */
/**
 * Shortens verbose local/cloud image model names exclusively for the closed top pill so narrow
 * phones show a clean, scannable identity instead of mid-token ellipsis. The open dropdown still
 * displays the full `model.displayName` verbatim.
 */
internal fun compactImageModelPillLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return trimmed
    var compact = trimmed
        .replace(Regex("(?i)\\bqwen[-_ ]image[-_ ]2\\.1\\b"), "Qwen 2.1")
        .replace(Regex("(?i)\\(\\s*2[- ]?step\\s+(q\\d+)\\s*\\)"), "· $1")
        .replace(Regex("(?i)\\(\\s*4[- ]?step\\s+(q\\d+)\\s*\\)"), "· $1")
        .replace(Regex("(?i)\\(\\s*(q\\d+(?:_\\w+)?)\\s*\\)"), "· $1")
        .replace(Regex("\\s+"), " ")
        .replace(Regex("\\s*·\\s*"), " · ")
        .trim()
    if (compact.length > 28) {
        compact = compact.replace(Regex("\\s*\\([^)]{1,18}\\)\\s*"), " ").replace(Regex("\\s+"), " ").trim()
    }
    return compact
}

@StringRes
internal fun imageEngineMenuEmptyTextRes(isCloud: Boolean, loading: Boolean): Int = when {
    isCloud -> R.string.image_engine_template_screens_empty_cloud_models
    loading -> R.string.image_engine_template_screens_empty_local_models_loading
    else -> R.string.image_engine_template_screens_empty_local_models
}

@Composable
// P9/S21: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageGenerationTerminalCard(job: ImageGenerationUiJob, onRetry: () -> Unit) {
    val darkTheme = LocalMcaDarkTheme.current
    val cancelledStatusText = stringResource(R.string.image_engine_template_screens_status_cancelled)
    val cancelledMessageText =
        stringResource(R.string.image_engine_template_screens_generation_cancelled)
    val retryText = stringResource(R.string.image_engine_template_screens_retry)
    val regenerateText = stringResource(
        R.string.image_engine_template_screens_regenerate_with_original_parameters
    )
    // 判据是 job.status 这个与语言无关的枚举（生产端由 ImageGenerationStatusRecord 映射），
    // 不是 job.statusLabel：后者是按当前语言投影出来的展示文案，英文界面下按中文标签比较恒不成立。
    val cancelled = job.status == ImageGenerationUiStatus.CANCELLED
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFF4F6F9),
        shape = RoundedCornerShape(22.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (cancelled) cancelledStatusText else job.statusLabel,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    job.prompt,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (darkTheme) MaterialTheme.colorScheme.onSurface else Color(0xFF202124)
                )
                if (job.modelName.isNotBlank()) {
                    Text(
                        job.modelName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp
                    )
                }
                Text(
                    job.message.ifBlank { if (cancelled) cancelledMessageText else job.statusLabel },
                    maxLines = 2,
                    color = if (darkTheme) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF5F6368),
                    fontSize = 13.sp
                )
            }
            McaButton(style = McaButtonStyle.Text,onClick = onRetry) {
                Text(if (cancelled) regenerateText else retryText)
            }
        }
    }
}

// P9/S21: private→internal（作为提升入口的签名类型/元素类型需要同等可见性）
internal data class ImagePromptTemplate(
    // 标题存字符串资源 id：模板卡片在 composition 里通过 stringResource(template.title) 解析。
    // 字段名保持 title，是因为 ImageGalleryHome.kt 的 LazyRow 用它做稳定 key
    // （key = { it.title }），而本任务不允许改其它 .kt；资源 id 是编译期常量，
    // 作为 key 依然唯一、稳定，并且与本机语言无关。
    @StringRes val title: Int,
    val prompt: String,
    val negativePrompt: String,
    val imageRes: Int,
    val accent: Color
)

// P9/S21: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal val imagePromptTemplates = listOf(
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_liquid_garden,
        "luminous blue-white liquid metal garden, flowing chrome blossoms, polished silver petals, soft studio lighting, delicate cinematic 3D render, shallow depth of field, pristine reflective surfaces, elegant futuristic atmosphere",
        "blurry, low quality, distorted geometry, warped metal, misshapen flowers, oversaturated colors, harsh shadows, watermark, text, logo, jpeg artifacts",
        R.drawable.template_liquid_garden,
        Color(0xFF7EA9F5)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_work_island,
        "morning light island desk, blue-white minimalist workspace, clean futuristic office setup, soft sunrise glow through large windows, tidy surfaces, gentle reflections, professional 3D product render, inviting calm atmosphere",
        "clutter, messy cables, low quality, blurry, dim lighting, warped perspective, reflected glare, watermark, text, logo, oversaturated colors",
        R.drawable.template_work_island,
        Color(0xFF74A2E8)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_mountain_memo,
        "mountain and sea sticky-note collage, misty blue ink-wash painting style, embossed paper texture, layered memo cards, tranquil distant landscape, soft fog, delicate brushwork, harmonious balanced composition",
        "sharp harsh edges, overly bright, low contrast, smudged notes, illegible handwriting, cluttered layout, blurry, watermark, text, logo, jpeg artifacts",
        R.drawable.template_mountain_memo,
        Color(0xFF8BAFA9)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_paper_avatar,
        "paper-cut character portrait, layered pale blue background, glowing blue pencil accent, delicate cut-paper shadows, crisp clean silhouette, dreamy studio lighting, minimal elegant illustration, subtle paper grain",
        "low resolution, blurry edges, torn paper fragments, distorted face, harsh shadows, oversaturated colors, text, watermark, logo, messy composition",
        R.drawable.template_paper_avatar,
        Color(0xFF8BB7F0)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_travel_journal,
        "travel journal collage, mountain and sea vista, warm analog film tones, vintage paper ticket and map layers, sunlit horizon, nostalgic handmade texture, rich layered composition, gentle photographic grain",
        "cold blue cast, washed-out colors, cluttered layout, unreadable text, low quality, blurry, watermark, logo, oversaturated highlights, harsh contrast",
        R.drawable.template_travel_journal,
        Color(0xFFD4A36D)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_mono_comic,
        "black and white comic illustration, small hand-drawn robot character, bold clean ink lines, white background, expressive pose, retro manga style, strong visual hierarchy, no text, crisp monochrome artwork",
        "color, text, speech bubbles, sound effects, watermark, noise, blurry, awkward anatomy, broken linework, low quality, gray gradient",
        R.drawable.template_mono_comic,
        Color(0xFF7F8795)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_future_city,
        "glass-domed futuristic city, blue-white soft lighting, lush green plants along clean boulevards, soaring transparent architecture, morning mist, optimistic sci-fi atmosphere, detailed wide cinematic 3D render",
        "dark grungy dystopia, neon overload, smog, low quality, blurry, warped buildings, text, watermark, logo, overcrowded scene, harsh shadows",
        R.drawable.template_future_city,
        Color(0xFF79B6E8)
    ),
    ImagePromptTemplate(
        R.string.image_engine_template_screens_template_ceramic_dessert,
        "delicate pale blue ceramic dessert, pastel glaze, soft morning window light, minimalist still life photography, gentle shadows, smooth porcelain texture, airy elegant styling, high-end food photography",
        "harsh shadows, overexposed, dull colors, cracked ceramic, messy background, text, watermark, logo, low quality, blurry, plasticky texture",
        R.drawable.template_ceramic_dessert,
        Color(0xFFB7D9A7)
    )
)

@Composable
// P9/S21: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageTemplateCard(
    template: ImagePromptTemplate,
    cardWidth: Dp,
    onClick: () -> Unit
) {
    val darkTheme = LocalMcaDarkTheme.current
    val templateTitle = stringResource(template.title)
    Column(
        modifier = Modifier
            .width(cardWidth)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Surface(
            modifier = Modifier
                .width(cardWidth)
                .height(cardWidth * 1.28f),
            color = if (darkTheme) MaterialTheme.colorScheme.surface else Color.White,
            shape = RoundedCornerShape(16.dp),
            shadowElevation = 2.dp,
            border = BorderStroke(0.8.dp, template.accent.copy(alpha = if (darkTheme) 0.28f else 0.22f))
        ) {
            Image(
                painter = painterResource(template.imageRes),
                contentDescription = templateTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Text(
            templateTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (darkTheme) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f) else Color(0xFF47505E),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
