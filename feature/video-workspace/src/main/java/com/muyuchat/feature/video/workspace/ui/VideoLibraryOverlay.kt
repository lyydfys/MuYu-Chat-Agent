package com.muyuchat.feature.video.workspace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.video.contract.VideoDeleteResult
import com.muyuchat.core.video.contract.VideoMediaProjection
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Published-video library (V1-05): a large dialog over the workspace that renders the owner's
 * media projection. Thumbnails come from MediaMetadataRetriever on an IO thread with a retryable
 * placeholder; playback opens the platform player; share/save-as only use the opaque content
 * URI. Deleting is confirmed first and only the port's Deleted result closes the confirmation —
 * failed/unknown results are shown with their real code and detail.
 *
 * Every user-visible string of this overlay lives in
 * values/strings_videow_video_library_overlay.xml and is read through `stringResource` at
 * composable scope. The SAF launcher callback and the port's delete result callback run outside
 * composition, so they format the same resources through `context.getString` instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoLibraryHost(
    viewModel: VideoWorkspaceViewModel,
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val media by viewModel.media.collectAsStateWithLifecycle()
    val loaded by viewModel.mediaLoaded.collectAsStateWithLifecycle()
    val loadError by viewModel.mediaError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 提示自带严重度：配色只看这个布尔值，不再从文案里猜「失败 / 已阻止」。
    var notice by remember { mutableStateOf<VideoLibraryNotice?>(null) }
    var playingMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteBusy by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    var savingMediaId by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<VideoMediaProjection?>(null) }

    // Fixed notices the non-composable callbacks below cannot read themselves; the parameterised
    // receipts are formatted from the same resource file through `context.getString`.
    val shareOpenedNotice = stringResource(R.string.video_library_overlay_share_opened)
    val deletedNotice = stringResource(R.string.video_library_overlay_deleted)
    val continueLastFrameFailedNotice = stringResource(R.string.video_library_overlay_continue_last_frame_failed)
    val duplicateParamsMissingNotice = stringResource(R.string.video_library_overlay_duplicate_params_missing)

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(VIDEO_SAVE_MIME_TYPE),
    ) { target ->
        val source = pendingSave
        pendingSave = null
        if (target == null || source == null) return@rememberLauncherForActivityResult
        savingMediaId = source.mediaId.value
        notice = null
        scope.launch {
            val outcome = runCatching {
                copyVideoToDocument(context, source.reference, target)
            }
            savingMediaId = null
            outcome.onSuccess { copied ->
                notice = VideoLibraryNotice(
                    text = context.getString(
                        R.string.video_library_overlay_saved,
                        formatVideoBytes(copied),
                    ),
                    isError = false,
                )
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                notice = VideoLibraryNotice(
                    text = context.getString(
                        R.string.video_library_overlay_save_failed,
                        failure.message ?: failure.javaClass.simpleName,
                    ),
                    isError = true,
                )
            }
        }
    }

    val playing = media.firstOrNull { it.mediaId.value == playingMediaId }
    val deleteTarget = media.firstOrNull { it.mediaId.value == deleteMediaId }
    LaunchedEffect(media, playingMediaId, deleteMediaId) {
        if (playingMediaId != null && playing == null) playingMediaId = null
        if (deleteMediaId != null && deleteTarget == null) deleteMediaId = null
    }

    VideoLibraryDialog(
        media = media,
        loaded = loaded,
        loadError = loadError,
        notice = notice,
        savingMediaId = savingMediaId,
        canRetry = viewModel.executionWired,
        onRetry = viewModel::refreshMedia,
        onPlay = { item -> playingMediaId = item.mediaId.value },
        onShare = { item ->
            // shareVideo 非 null 表示分享被阻止（失败）；null 表示已打开分享面板。
            val blocked = shareVideo(context, item)
            notice = VideoLibraryNotice(
                text = blocked ?: shareOpenedNotice,
                isError = blocked != null,
            )
        },
        onSave = { item ->
            if (savingMediaId == null) {
                pendingSave = item
                try {
                    saveLauncher.launch(defaultVideoExportName())
                } catch (failure: Throwable) {
                    pendingSave = null
                    notice = VideoLibraryNotice(
                        text = context.getString(
                            R.string.video_library_overlay_save_failed,
                            failure.message ?: failure.javaClass.simpleName,
                        ),
                        isError = true,
                    )
                }
            }
        },
        onDelete = { item ->
            deleteMediaId = item.mediaId.value
            deleteError = null
        },
        onContinueLastFrame = { item ->
            scope.launch {
                val frame = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    extractLastFrameToCache(context, item)
                }
                if (frame != null) {
                    viewModel.continueFromLastFrame(item, frame.absolutePath)
                    onDismiss()
                } else {
                    notice = VideoLibraryNotice(continueLastFrameFailedNotice, isError = true)
                }
            }
        },
        onDuplicateParams = { item ->
            if (viewModel.restoreFromMedia(item)) {
                onDismiss()
            } else {
                notice = VideoLibraryNotice(duplicateParamsMissingNotice, isError = true)
            }
        },
        onDismiss = onDismiss,
    )

    if (playing != null) {
        VideoPlayerDialog(
            media = playing,
            onDismiss = { playingMediaId = null },
        )
    }

    if (deleteTarget != null) {
        VideoDeleteConfirmDialog(
            busy = deleteBusy,
            error = deleteError,
            onConfirm = {
                if (!deleteBusy) {
                    deleteBusy = true
                    deleteError = null
                    viewModel.deleteMedia(deleteTarget.mediaId) { result ->
                        deleteBusy = false
                        when (result) {
                            is VideoDeleteResult.Deleted -> {
                                deleteMediaId = null
                                deleteError = null
                                notice = VideoLibraryNotice(
                                    text = deletedNotice,
                                    isError = false,
                                )
                            }

                            is VideoDeleteResult.Unknown -> {
                                deleteError = context.getString(
                                    R.string.video_library_overlay_delete_unknown,
                                    result.mediaId.value,
                                )
                            }

                            is VideoDeleteResult.Failed -> {
                                deleteError = context.getString(
                                    R.string.video_library_overlay_delete_failed,
                                    result.code.name,
                                    result.detail,
                                )
                            }
                        }
                    }
                }
            },
            onDismiss = {
                if (!deleteBusy) {
                    deleteMediaId = null
                    deleteError = null
                }
            },
        )
    }
}

/**
 * 一条作品库提示：文案 + 严重度。
 *
 * 严重度必须由产生它的地方显式给出。之前用「提示里是否含『失败』」判断，
 * 英文界面上恒不成立，错误提示不会标红 —— 那是语言绑定缺陷。
 */
private data class VideoLibraryNotice(val text: String, val isError: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoLibraryDialog(
    media: List<VideoMediaProjection>,
    loaded: Boolean,
    loadError: String?,
    notice: VideoLibraryNotice?,
    savingMediaId: String?,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onPlay: (VideoMediaProjection) -> Unit,
    onShare: (VideoMediaProjection) -> Unit,
    onSave: (VideoMediaProjection) -> Unit,
    onDelete: (VideoMediaProjection) -> Unit,
    onContinueLastFrame: (VideoMediaProjection) -> Unit,
    onDuplicateParams: (VideoMediaProjection) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 14.dp)
                .testTag("video.library"),
            color = MaterialTheme.colorScheme.background,
            shape = McaShape.Sheet,
        ) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    TopAppBar(
                        expandedHeight = 52.dp,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        title = {
                            Text(
                                stringResource(R.string.video_library_overlay_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        },
                        navigationIcon = {
                            McaIconButton(
                                contentDescription = stringResource(
                                    R.string.video_library_overlay_close_a11y,
                                ),
                                onClick = onDismiss,
                                glyphSize = McaIconSize.M,
                                modifier = Modifier.testTag("video.library_close"),
                            ) {
                                Icon(McaIcons.Close, contentDescription = null)
                            }
                        },
                        actions = {
                            if (loaded && loadError == null && media.isNotEmpty()) {
                                Text(
                                    stringResource(
                                        R.string.video_library_overlay_count,
                                        media.size,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = 16.dp),
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                },
            ) { innerPadding ->
                Column(Modifier.fillMaxSize().padding(innerPadding)) {
                    if (notice != null) {
                        Text(
                            notice.text,
                            style = MaterialTheme.typography.bodySmall,
                            // 配色读严重度，不读文案：英文界面下同样会标红。
                            color = if (notice.isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("video.library_notice"),
                        )
                    }
                    when {
                        loadError != null -> LibraryErrorState(loadError, canRetry, onRetry)
                        !loaded -> LibraryLoadingState()
                        media.isEmpty() -> LibraryEmptyState()
                        else -> LazyColumn(
                            modifier = Modifier.fillMaxSize().testTag("video.library_list"),
                            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(media, key = { it.mediaId.value }) { item ->
                                VideoMediaCard(
                                    media = item,
                                    saving = savingMediaId == item.mediaId.value,
                                    deleteEnabled = savingMediaId != item.mediaId.value,
                                    onPlay = { onPlay(item) },
                                    onShare = { onShare(item) },
                                    onSave = { onSave(item) },
                                    onDelete = { onDelete(item) },
                                    onContinueLastFrame = { onContinueLastFrame(item) },
                                    onDuplicateParams = { onDuplicateParams(item) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryLoadingState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.video_library_overlay_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LibraryEmptyState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp).testTag("video.library_empty"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            McaIcons.PlayArrow,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.video_library_overlay_empty_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.video_library_overlay_empty_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LibraryErrorState(message: String, canRetry: Boolean, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp).testTag("video.library_error"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            McaIcons.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.video_library_overlay_load_failed),
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        if (canRetry) {
            A11yLabeledControl(
                contentDescription = stringResource(R.string.video_library_overlay_retry_a11y),
                onClick = onRetry,
            ) {
                McaButton(
                    onClick = onRetry,
                    style = McaButtonStyle.Outlined,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("video.library_retry"),
                ) {
                    Text(stringResource(R.string.video_library_overlay_retry))
                }
            }
        } else {
            Text(
                stringResource(R.string.video_library_overlay_retry_unwired),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VideoMediaCard(
    media: VideoMediaProjection,
    saving: Boolean,
    deleteEnabled: Boolean,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onContinueLastFrame: () -> Unit,
    onDuplicateParams: () -> Unit,
) {
    // The creation stamp feeds both the metadata line and the spoken identity of every action, so
    // it is resolved once per card and never re-parsed per button.
    val createdAtStamp = formatVideoCreatedAt(media.createdAtMs)
    val createdAtLine = stringResource(R.string.video_library_overlay_created_at, createdAtStamp)
    val mediaIdentity = stringResource(
        R.string.video_library_overlay_identity,
        formatVideoResolution(media.width, media.height),
        createdAtStamp,
    )
    val playLabel = stringResource(R.string.video_library_overlay_play)
    val playDescription = stringResource(R.string.video_library_overlay_play_a11y, mediaIdentity)
    val shareLabel = stringResource(R.string.video_library_overlay_share)
    val shareDescription = stringResource(R.string.video_library_overlay_share_a11y, mediaIdentity)
    val saveLabel = stringResource(R.string.video_library_overlay_save)
    val savingLabel = stringResource(R.string.video_library_overlay_saving_short)
    val saveDescription = stringResource(R.string.video_library_overlay_save_a11y, mediaIdentity)
    val savingDescription = stringResource(
        R.string.video_library_overlay_saving_a11y,
        mediaIdentity,
    )
    val deleteLabel = stringResource(R.string.video_library_overlay_delete)
    val deleteDescription = stringResource(
        R.string.video_library_overlay_delete_a11y,
        mediaIdentity,
    )
    val savingReceipt = stringResource(R.string.video_library_overlay_saving)
    val continueLastFrameLabel = stringResource(R.string.video_library_overlay_continue_last_frame)
    val continueLastFrameA11y = stringResource(R.string.video_library_overlay_continue_last_frame_a11y, mediaIdentity)
    val duplicateParamsLabel = stringResource(R.string.video_library_overlay_duplicate_params)
    val duplicateParamsA11y = stringResource(R.string.video_library_overlay_duplicate_params_a11y, mediaIdentity)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = Modifier.fillMaxWidth().testTag("video.media_row"),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                VideoThumbnail(
                    media = media,
                    modifier = Modifier.width(132.dp).height(74.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        formatVideoClipDuration(media.durationUs),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    val specLine = if (media.frameCount > 0L) {
                        stringResource(
                            R.string.video_library_overlay_meta_frames,
                            formatVideoResolution(media.width, media.height),
                            media.frameCount,
                            media.fps,
                        )
                    } else {
                        stringResource(
                            R.string.video_library_overlay_meta,
                            formatVideoResolution(media.width, media.height),
                            media.fps,
                        )
                    }
                    Text(
                        specLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatVideoBytes(media.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        createdAtLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (saving) {
                    Text(
                        savingReceipt,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                MediaAction(
                    label = playLabel,
                    icon = McaIcons.PlayArrow,
                    contentDescription = playDescription,
                    testTag = "video.media_play",
                    onClick = onPlay,
                )
                MediaAction(
                    label = shareLabel,
                    icon = McaIcons.Share,
                    contentDescription = shareDescription,
                    testTag = "video.media_share",
                    onClick = onShare,
                )
                MediaAction(
                    label = if (saving) savingLabel else saveLabel,
                    icon = McaIcons.FileDownload,
                    contentDescription = if (saving) savingDescription else saveDescription,
                    testTag = "video.media_save",
                    onClick = onSave,
                    enabled = !saving,
                )
                MediaAction(
                    label = deleteLabel,
                    icon = McaIcons.Delete,
                    contentDescription = deleteDescription,
                    testTag = "video.media_delete",
                    onClick = onDelete,
                    enabled = deleteEnabled,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                A11yLabeledControl(
                    contentDescription = continueLastFrameA11y,
                    onClick = onContinueLastFrame,
                ) {
                    McaButton(
                        onClick = onContinueLastFrame,
                        style = McaButtonStyle.Tonal,
                        modifier = Modifier.testTag("video.media_continue_last_frame"),
                    ) { Text(continueLastFrameLabel) }
                }
                A11yLabeledControl(
                    contentDescription = duplicateParamsA11y,
                    onClick = onDuplicateParams,
                ) {
                    McaButton(
                        onClick = onDuplicateParams,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier.testTag("video.media_duplicate_params"),
                    ) { Text(duplicateParamsLabel) }
                }
            }
        }
    }
}

@Composable
private fun MediaAction(
    label: String,
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        McaIconButton(
            contentDescription = contentDescription,
            onClick = onClick,
            enabled = enabled,
            tint = tint,
            glyphSize = McaIconSize.M,
            modifier = Modifier.testTag(testTag),
        ) {
            Icon(icon, contentDescription = null)
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
    }
}

