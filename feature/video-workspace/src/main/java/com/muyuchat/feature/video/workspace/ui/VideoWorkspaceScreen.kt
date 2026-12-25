package com.muyuchat.feature.video.workspace.ui

import android.content.Intent
import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.feature.video.workspace.AdvancedVideoRoute
import com.muyuchat.core.designsystem.mcaGlassCardBorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoPromptExpandResult
import com.muyuchat.core.video.contract.VideoSubmitResult
import com.muyuchat.feature.video.workspace.ImportUiState
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel
import com.muyuchat.feature.video.workspace.readWorkflowApiJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The video workspace page (proposal §9.2). Simplified mode shows the executable chain of the
 * real draft — rows come from the document, values from the document, issues from the shared
 * validator; tapping a row opens the parameter sheet. Advanced mode swaps in the node canvas
 * and the accessible node list. The primary action is honest: unwired execution is refused with
 * a typed reason, never simulated.
 *
 * V1-05 adds the published-video library (playback/share/save-as/delete) through the top-bar
 * "作品" entry and the API-format workflow import entry. Both are driven by the injected ports;
 * the page never fabricates a media row, a run stage or an import success.
 *
 * The onboarding pass keeps the first screen for the mode, the engine state and the model card:
 * the two engine switches share one compact settings card, and the guide plus the example prompts
 * are two collapsed accordion cards right below the model card. [onUsePrompt] is an optional
 * override so a caller can redirect those taps without changing the page's default.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoWorkspaceScreen(
    viewModel: VideoWorkspaceViewModel,
    onExit: () -> Unit,
    /**
     * Optional receiver of the example-prompt taps. When null (the default) the page writes the
     * sentence into the current draft's text node itself, so existing call sites stay unchanged.
     */
    onUsePrompt: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val viewMode by viewModel.viewMode.collectAsStateWithLifecycle()
    val selectedNodeId by viewModel.selectedNodeId.collectAsStateWithLifecycle()
    val connectRejection by viewModel.lastConnectRejection.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val remoteState by viewModel.remoteState.collectAsStateWithLifecycle()
    val externalEngineEnabled by viewModel.externalEngineEnabled.collectAsStateWithLifecycle()
    val fullVaeDecode by viewModel.fullVaeDecode.collectAsStateWithLifecycle()
    val interpolationFactor by viewModel.interpolationFactor.collectAsStateWithLifecycle()
    val teBackend by viewModel.teBackend.collectAsStateWithLifecycle()
    val videoModelFamily by viewModel.videoModelFamily.collectAsStateWithLifecycle()
    val miniMaxH3Recipe by viewModel.miniMaxH3Recipe.collectAsStateWithLifecycle()
    val miniMaxH3VaeMode by viewModel.miniMaxH3VaeMode.collectAsStateWithLifecycle()
    val miniMaxH3VaeBackend by viewModel.miniMaxH3VaeBackend.collectAsStateWithLifecycle()
    val miniMaxH3AudioEnabled by viewModel.miniMaxH3AudioEnabled.collectAsStateWithLifecycle()
    val miniMaxH3Width by viewModel.miniMaxH3Width.collectAsStateWithLifecycle()
    val miniMaxH3Height by viewModel.miniMaxH3Height.collectAsStateWithLifecycle()
    val miniMaxH3Frames by viewModel.miniMaxH3Frames.collectAsStateWithLifecycle()
    val miniMaxH3DitMode by viewModel.miniMaxH3DitMode.collectAsStateWithLifecycle()
    val miniMaxH3UpscaleMode by viewModel.miniMaxH3UpscaleMode.collectAsStateWithLifecycle()
    val miniMaxH3StyleLoras by viewModel.miniMaxH3StyleLoras.collectAsStateWithLifecycle()
    val miniMaxH3FaceRestore by viewModel.miniMaxH3FaceRestoreEnabled.collectAsStateWithLifecycle()
    val miniMaxH3EndImageUri by viewModel.miniMaxH3EndImageUri.collectAsStateWithLifecycle()
    val miniMaxH3LongRunDismissed by viewModel.miniMaxH3LongRunConfirmDismissed.collectAsStateWithLifecycle()
    val advancedSubTab by viewModel.advancedSubTab.collectAsStateWithLifecycle()
    val loraCatalog by viewModel.loraCatalog.collectAsStateWithLifecycle()
    val loraSelections by viewModel.customLoraSelections.collectAsStateWithLifecycle()
    val miniMaxH3Assets by viewModel.miniMaxH3Assets.collectAsStateWithLifecycle()
    val promptExpanding by viewModel.promptExpanding.collectAsStateWithLifecycle()
    var submitNotice by remember { mutableStateOf<String?>(null) }
    var promptNotice by remember { mutableStateOf<String?>(null) }
    var loraStatusNotice by remember { mutableStateOf<String?>(null) }
    var showLibrary by rememberSaveable { mutableStateOf(false) }
    var pendingLongRunEtaSec by remember { mutableStateOf<Int?>(null) }
    var pendingExportContent by remember { mutableStateOf<String?>(null) }
    val document = viewModel.document()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loraStore = remember(context) {
        com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore(
            java.io.File(context.filesDir, "video_models"),
        )
    }
    val reloadLoraCatalog: () -> Unit = {
        scope.launch {
            val entries = withContext(Dispatchers.IO) { loraStore.listAll() }
            viewModel.updateLoraCatalog(entries)
        }
    }
    androidx.compose.runtime.LaunchedEffect(loraStore) {
        val entries = withContext(Dispatchers.IO) { loraStore.listAll() }
        viewModel.updateLoraCatalog(entries)
    }

    // Text that the non-composable scopes below cannot read themselves (launcher callbacks, the
    // submit callbacks and the semantics blocks); composable scopes read their resources in place.
    val promptFilledNotice = stringResource(R.string.video_workspace_screen_prompt_filled)
    val promptNoTextNodeNotice = stringResource(R.string.video_workspace_screen_prompt_no_text_node)
    val promptFilledEditableNotice =
        stringResource(R.string.video_workspace_screen_prompt_filled_editable)
    val simpleImageMissingNotice =
        stringResource(R.string.video_simple_image_missing_notice)
    val importCannotOpenError = stringResource(R.string.video_workspace_screen_import_cannot_open)
    val submitAdmittedNotice = stringResource(R.string.video_workspace_screen_submit_admitted)
    val remoteSubmitAdmittedNotice =
        stringResource(R.string.video_workspace_screen_remote_submit_admitted)
    val exportSuccessNotice = stringResource(R.string.video_workspace_screen_export_success)
    val exportFailedNotice = stringResource(R.string.video_workspace_screen_export_failed)
    val optionalDeletedNotice = stringResource(R.string.video_workspace_screen_optional_deleted)
    val optionalDeleteMissingNotice = stringResource(R.string.video_workspace_screen_optional_delete_missing)
    val loraImportingNotice = stringResource(R.string.video_workspace_screen_lora_importing)
    val loraUnreadableError = stringResource(R.string.video_workspace_screen_lora_unreadable)
    val loraScanningNotice = stringResource(R.string.video_workspace_screen_lora_scanning)
    val loraDownloadingNotice = stringResource(R.string.video_workspace_screen_lora_downloading)
    val loraDeletedNotice = stringResource(R.string.video_workspace_screen_lora_deleted)
    val exportRecipeLabel = stringResource(R.string.video_workspace_screen_export_recipe)
    val exportRecipeA11y = stringResource(R.string.video_workspace_screen_export_recipe_a11y)
    val exportComfyApiLabel = stringResource(R.string.video_workspace_screen_export_comfy_api)
    val exportComfyApiA11y = stringResource(R.string.video_workspace_screen_export_comfy_api_a11y)

    /**
     * Example prompts target the draft's text node instead of a fixed node id, so an imported or
     * hand-edited graph works too. When the draft has no text node the tap is reported instead of
     * being dropped silently; a caller-supplied [onUsePrompt] takes precedence.
     */
    val fillPrompt: (String) -> Unit = { prompt ->
        val override = onUsePrompt
        if (override != null) {
            override(prompt)
            promptNotice = promptFilledNotice
        } else {
            val inputNode = viewModel.document().nodes.firstOrNull {
                it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId
            }
            if (inputNode == null) {
                promptNotice = promptNoTextNodeNotice
            } else {
                viewModel.setParam(
                    inputNode.nodeId,
                    "prompt",
                    VideoNodeValue.TextValue(prompt),
                )
                promptNotice = promptFilledEditableNotice
            }
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            var fileName: String? = null
            val read = runCatching {
                withContext(Dispatchers.IO) {
                    fileName = queryDocumentDisplayName(context.contentResolver, uri)
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error(importCannotOpenError)
                    input.use { stream -> readWorkflowApiJson(stream) }
                }
            }
            read.onSuccess { json ->
                val recipe = com.muyuchat.core.video.contract.VideoRecipeCodec.decodeRecipeJson(json)
                if (recipe != null) {
                    viewModel.importRecipe(recipe)
                    submitNotice = context.getString(
                        R.string.video_workspace_screen_recipe_imported,
                        fileName ?: "recipe",
                    )
                } else {
                    viewModel.previewWorkflowApi(json, fileName)
                }
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                viewModel.failImportedFile(
                    fileName,
                    context.getString(
                        R.string.video_workspace_screen_import_read_failed,
                        failure.message ?: failure.javaClass.simpleName,
                    ),
                )
            }
        }
    }

    val inputImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModel.setInputImage(uri.toString())
        if (submitNotice == simpleImageMissingNotice) {
            submitNotice = null
        }
    }
    val inputImageUri by viewModel.inputImageUri.collectAsStateWithLifecycle()
    val recentImages by viewModel.recentImages.collectAsStateWithLifecycle()
    val executionEngineMode by viewModel.executionEngineMode.collectAsStateWithLifecycle()
    val cloudConfig by viewModel.cloudSettings.cloudConfig.collectAsStateWithLifecycle()
    val cloudModels by viewModel.cloudSettings.cloudModels.collectAsStateWithLifecycle()
    val cloudModelsLoading by viewModel.cloudSettings.cloudModelsLoading.collectAsStateWithLifecycle()
    val cloudProbeResult by viewModel.cloudSettings.cloudProbeResult.collectAsStateWithLifecycle()
    val cloudProbing by viewModel.cloudSettings.cloudProbing.collectAsStateWithLifecycle()
    val cloudProgress by viewModel.cloudProgress.collectAsStateWithLifecycle()
    val nodeTargetOverrides by viewModel.nodeTargetOverrides.collectAsStateWithLifecycle()
    val cloudOutcome by viewModel.cloudLastResult.collectAsStateWithLifecycle()
    LaunchedEffect(cloudOutcome) {
        if (viewMode != VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
            when (val result = cloudOutcome) {
                is CloudVideoExecutionResult.Succeeded -> submitNotice =
                    context.getString(R.string.video_cloud_status_succeeded, result.localVideoPath)
                is CloudVideoExecutionResult.Failed -> submitNotice = result.message
                is CloudVideoExecutionResult.Canceled -> submitNotice = context.getString(R.string.video_cloud_status_canceled)
                null -> Unit
            }
        }
    }
    var recentImageFeedback by remember { mutableStateOf<String?>(null) }
    var recentPromptCandidate by remember { mutableStateOf<com.muyuchat.core.video.contract.VideoRecentImage?>(null) }
    val recentSelectedWithPromptNotice = stringResource(R.string.video_recent_images_selected_with_prompt)
    val recentSelectedKeepPromptNotice = stringResource(R.string.video_recent_images_selected_keep_prompt)
    val recentSelectedOnlyNotice = stringResource(R.string.video_recent_images_selected_only)
    val pendingI2vHandoff = viewModel.pendingI2vHandoff?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(pendingI2vHandoff) {
        if (pendingI2vHandoff != null) {
            viewModel.consumePendingI2vHandoff()
        }
    }
    LaunchedEffect(Unit) {
        viewModel.consumePendingI2vHandoff()
        viewModel.refreshRecentImages()
    }
    val onSelectRecentImage: (com.muyuchat.core.video.contract.VideoRecentImage) -> Unit = { item ->
        if (submitNotice == simpleImageMissingNotice) { submitNotice = null }
        when (viewModel.selectRecentImage(item, overwritePrompt = false)) {
            VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_AND_PROMPT -> {
                recentImageFeedback = recentSelectedWithPromptNotice
                recentPromptCandidate = null
            }
            VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_PRESERVED_EXISTING_PROMPT -> {
                recentImageFeedback = recentSelectedKeepPromptNotice
                recentPromptCandidate = item
            }
            VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_ONLY -> {
                recentImageFeedback = recentSelectedOnlyNotice
                recentPromptCandidate = null
            }
        }
    }
    val onApplyRecentImagePrompt: (com.muyuchat.core.video.contract.VideoRecentImage) -> Unit = { item ->
        viewModel.selectRecentImage(item, overwritePrompt = true)
        recentImageFeedback = recentSelectedWithPromptNotice
        recentPromptCandidate = null
    }
    val endImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModel.setMiniMaxH3EndImageUri(uri.toString())
    }
    val loraFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loraStatusNotice = loraImportingNotice
            val result = withContext(Dispatchers.IO) {
                val name = queryDocumentDisplayName(context.contentResolver, uri) ?: "custom.safetensors"
                loraStore.importFromStream(
                    displayName = name,
                    inputProvider = {
                        context.contentResolver.openInputStream(uri)
                            ?: error(loraUnreadableError)
                    },
                )
            }
            when (result) {
                is com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore.ImportResult.Imported -> {
                    reloadLoraCatalog()
                    loraStatusNotice = if (result.deduplicated) {
                        context.getString(R.string.video_workspace_screen_lora_dedup, result.entry.displayName)
                    } else {
                        context.getString(
                            R.string.video_workspace_screen_lora_imported,
                            result.entry.displayName,
                            result.entry.tensorCount,
                        )
                    }
                }
                is com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore.ImportResult.Rejected -> {
                    loraStatusNotice = result.reason
                }
            }
        }
    }
    val loraDirPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loraStatusNotice = loraScanningNotice
            val summary = withContext(Dispatchers.IO) {
                val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                    treeUri,
                    android.provider.DocumentsContract.getTreeDocumentId(treeUri),
                )
                var imported = 0
                var failed = 0
                context.contentResolver.query(
                    childrenUri,
                    arrayOf(
                        android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(0) ?: continue
                        val name = cursor.getString(1) ?: continue
                        if (!name.endsWith(".safetensors", ignoreCase = true)) continue
                        val docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val res = loraStore.importFromStream(
                            displayName = name,
                            inputProvider = {
                                context.contentResolver.openInputStream(docUri)
                                    ?: error(loraUnreadableError)
                            },
                        )
                        if (res is com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore.ImportResult.Imported) {
                            imported += 1
                        } else {
                            failed += 1
                        }
                    }
                }
                imported to failed
            }
            reloadLoraCatalog()
            loraStatusNotice = context.getString(
                R.string.video_workspace_screen_lora_scan_done,
                summary.first,
                summary.second,
            )
        }
    }
    val exportRecipeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { target ->
        val content = pendingExportContent
        pendingExportContent = null
        if (target == null || content == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(target)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            submitNotice = if (ok) exportSuccessNotice else exportFailedNotice
        }
    }

    val softGlass = LocalMcaSoftGlassTheme.current
    val scrollState = rememberScrollState()

    McaSoftGlassPageScope {
        Box(
            modifier = modifier
                .fillMaxSize()
                .mcaSoftGlassPageCanvas(),
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    TopAppBar(
                        expandedHeight = 52.dp,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        title = {
                            Text(
                                stringResource(R.string.video_workspace_screen_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        navigationIcon = {
                            McaIconButton(
                                contentDescription = stringResource(R.string.video_workspace_screen_back_to_chat),
                                onClick = onExit,
                                glyphSize = McaIconSize.M,
                            ) {
                                Icon(McaIcons.Back, contentDescription = null)
                            }
                        },
                        actions = {
                            McaIconButton(
                                contentDescription = stringResource(R.string.video_workspace_screen_library),
                                onClick = { showLibrary = true },
                                glyphSize = McaIconSize.M,
                                modifier = Modifier.testTag("video.library_open"),
                                onClickLabel = stringResource(
                                    R.string.video_workspace_screen_library_open,
                                ),
                            ) {
                                Icon(McaIcons.PlayArrow, contentDescription = null)
                            }
                            val simplifiedView = viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED
                            val toggleView: () -> Unit = {
                                viewModel.setViewMode(
                                    if (simplifiedView) {
                                        VideoWorkspaceViewModel.ViewMode.ADVANCED
                                    } else {
                                        VideoWorkspaceViewModel.ViewMode.SIMPLIFIED
                                    },
                                )
                            }
                            val advancedViewLabel = stringResource(R.string.video_workspace_screen_view_advanced)
                            val simplifiedViewLabel =
                                stringResource(R.string.video_workspace_screen_view_simplified)
                            A11yLabeledControl(
                                contentDescription = stringResource(
                                    if (simplifiedView) R.string.video_workspace_screen_switch_to_advanced
                                    else R.string.video_workspace_screen_switch_to_simplified,
                                ),
                                stateDescription = stringResource(
                                    if (simplifiedView) R.string.video_workspace_screen_state_simplified
                                    else R.string.video_workspace_screen_state_advanced,
                                ),
                                onClick = toggleView,
                            ) {
                                McaButton(
                                    onClick = toggleView,
                                    style = McaButtonStyle.Text,
                                    shape = ButtonDefaults.textShape,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(if (simplifiedView) advancedViewLabel else simplifiedViewLabel)
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                },
                bottomBar = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                if (softGlass) {
                                    MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                                } else {
                                    MaterialTheme.colorScheme.background
                                },
                            )
                            .imePadding(),
                    ) {
                        HorizontalDivider(
                            thickness = McaHairline.Width,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(
                                alpha = if (softGlass) 0.28f else 0.48f,
                            ),
                        )
                        val advanced = viewMode != VideoWorkspaceViewModel.ViewMode.SIMPLIFIED
                        val route = if (advanced) viewModel.advancedRoute(nodeTargetOverrides) else null
                        val cloudSelected = if (advanced) route == AdvancedVideoRoute.CLOUD
                            else executionEngineMode == VideoWorkspaceViewModel.ExecutionEngineMode.CLOUD
                        if (cloudSelected) {
                            CloudJobHistory(viewModel, cloudConfig, cloudProgress.stage) { submitNotice = null }
                        }
                        if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                            val activeNotice = submitNotice ?: promptNotice
                            val activeTag = if (submitNotice != null) "video.submit_notice" else "video.prompt_fill_notice"
                            activeNotice?.let { notice ->
                                Text(
                                    notice,
                                    style = if (submitNotice != null) {
                                        MaterialTheme.typography.bodySmall
                                    } else {
                                        MaterialTheme.typography.labelSmall
                                    },
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, top = 6.dp)
                                        .testTag(activeTag),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (viewMode == VideoWorkspaceViewModel.ViewMode.ADVANCED) {
                                McaIconButton(
                                    contentDescription = stringResource(R.string.video_workspace_screen_undo),
                                    onClick = viewModel::undo,
                                    glyphSize = McaIconSize.M,
                                ) {
                                    Icon(McaIcons.Undo, contentDescription = null)
                                }
                                McaIconButton(
                                    contentDescription = stringResource(R.string.video_workspace_screen_redo),
                                    onClick = viewModel::redo,
                                    glyphSize = McaIconSize.M,
                                ) {
                                    Icon(McaIcons.Redo, contentDescription = null)
                                }
                                Spacer(Modifier.weight(1f))
                            }
                            val runSubmitNow: () -> Unit = {
                                promptNotice = null
                                viewModel.submit { result ->
                                    submitNotice = when (result) {
                                        is VideoSubmitResult.Admitted -> {
                                            if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                                                scope.launch {
                                                    scrollState.animateScrollTo(scrollState.maxValue)
                                                }
                                            }
                                            submitAdmittedNotice
                                        }
                                        is VideoSubmitResult.Rejected -> context.getString(
                                            R.string.video_workspace_screen_submit_rejected,
                                            result.code.name,
                                            result.detail,
                                        )
                                    }
                                }
                            }
                            val isCloudRunning = cloudProgress.stage in setOf(
                                com.muyuchat.core.video.contract.CloudVideoStage.PREPARING,
                                com.muyuchat.core.video.contract.CloudVideoStage.SUBMITTING,
                                com.muyuchat.core.video.contract.CloudVideoStage.QUEUED,
                                com.muyuchat.core.video.contract.CloudVideoStage.GENERATING,
                                com.muyuchat.core.video.contract.CloudVideoStage.DOWNLOADING,
                                com.muyuchat.core.video.contract.CloudVideoStage.PUBLISHING,
                            )
                            val generate: () -> Unit = {
                                if (route == AdvancedVideoRoute.UNSUPPORTED && !isCloudRunning) {
                                    submitNotice = context.getString(R.string.video_dag_unsupported)
                                } else if (cloudSelected || isCloudRunning) {
                                    if (isCloudRunning) {
                                        viewModel.cancelCloudVideo()
                                        submitNotice = context.getString(R.string.video_cloud_status_canceled)
                                    } else {
                                        promptNotice = null
                                        submitNotice = null
                                        viewModel.submitCloudVideo(advanced = advanced)
                                    }
                                } else if (mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO &&
                                    inputImageUri.isNullOrBlank()
                                ) {
                                    promptNotice = null
                                    submitNotice = simpleImageMissingNotice
                                } else {
                                    val etaSec = viewModel.estimateCurrentEtaSeconds()
                                    if (videoModelFamily == "minimax_h3" &&
                                        !miniMaxH3LongRunDismissed &&
                                        etaSec > com.muyuchat.feature.video.workspace.MiniMaxH3EtaEstimator.LONG_RUN_ADVISORY_SECONDS
                                    ) {
                                        pendingLongRunEtaSec = etaSec
                                    } else {
                                        runSubmitNow()
                                    }
                                }
                            }
                            val generateLabel = stringResource(
                                when {
                                    isCloudRunning -> R.string.video_cloud_cancel_cta
                                    cloudSelected -> R.string.video_cloud_generate_cta
                                    !viewModel.executionWired -> R.string.video_workspace_screen_generate_unwired
                                    viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED ->
                                        R.string.video_simple_generate_cta
                                    else -> R.string.video_workspace_screen_generate
                                },
                            )
                            A11yLabeledControl(
                                contentDescription = if (cloudSelected || isCloudRunning) generateLabel else stringResource(
                                    if (viewModel.executionWired) R.string.video_workspace_screen_generate_video
                                    else R.string.video_workspace_screen_generate_video_unwired,
                                ),
                                stateDescription = if (cloudSelected || isCloudRunning || viewModel.executionWired) {
                                    null
                                } else {
                                    stringResource(R.string.video_workspace_screen_execution_unwired_state)
                                },
                                onClick = generate,
                                modifier = if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                                    Modifier.fillMaxWidth()
                                } else {
                                    Modifier
                                },
                            ) {
                                McaButton(
                                    onClick = generate,
                                    style = McaButtonStyle.Primary,
                                    modifier = Modifier
                                        .then(
                                            if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                                                Modifier.fillMaxWidth()
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .heightIn(min = 48.dp)
                                        .testTag("video.generate_primary"),
                                ) {
                                    Text(generateLabel)
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .mcaTopScrollEdgeFade(scrolled = scrollState.value > 0, fadeHeight = 16.dp)
                        .verticalScroll(scrollState)
                        .testTag("video.workspace")
                        .padding(horizontal = 16.dp),
                ) {
                    TemplateModeRow(mode, viewModel)
                    if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                        val handleSubmitResult: (VideoSubmitResult) -> Unit = { result ->
                            submitNotice = when (result) {
                                is VideoSubmitResult.Admitted -> {
                                    if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                                        scope.launch {
                                            scrollState.animateScrollTo(scrollState.maxValue)
                                        }
                                    }
                                    submitAdmittedNotice
                                }
                                is VideoSubmitResult.Rejected -> context.getString(
                                    R.string.video_workspace_screen_submit_rejected,
                                    result.code.name,
                                    result.detail,
                                )
                            }
                        }
                        SimpleVideoCreationSection(
                            viewModel = viewModel,
                            mode = mode,
                            inputImageUri = inputImageUri,
                            externalEngineEnabled = externalEngineEnabled,
                            fullVaeDecode = fullVaeDecode,
                            interpolationFactor = interpolationFactor,
                            teBackend = teBackend,
                            onPickImage = { inputImagePicker.launch(arrayOf("image/*")) },
                            onClearImage = { viewModel.setInputImage(null) },
                            onUseExamplePrompt = { prompt ->
                                submitNotice = null
                                if (viewModel.updatePrompt(prompt)) {
                                    promptNotice = promptFilledNotice
                                } else {
                                    promptNotice = promptNoTextNodeNotice
                                }
                            },
                            onSwitchToAdvanced = {
                                viewModel.setViewMode(VideoWorkspaceViewModel.ViewMode.ADVANCED)
                            },
                            onPickEndFrame = { endImagePicker.launch(arrayOf("image/*")) },
                            onImportLora = { loraFilePicker.launch(arrayOf("*/*")) },
                            onExpandPrompt = {
                                submitNotice = null
                                viewModel.expandCurrentPrompt { result ->
                                    promptNotice = when (result) {
                                        is VideoPromptExpandResult.Expanded -> context.getString(
                                            R.string.video_simple_expand_prompt_success,
                                            result.providerLabel.ifBlank { "LLM" },
                                        )
                                        is VideoPromptExpandResult.Unavailable -> context.getString(
                                            R.string.video_simple_expand_prompt_unavailable,
                                            result.reason,
                                        )
                                        is VideoPromptExpandResult.Failed -> context.getString(
                                            R.string.video_simple_expand_prompt_failed,
                                            result.reason,
                                        )
                                    }
                                }
                            },
                            promptExpanding = promptExpanding,
                            recentImages = recentImages,
                            recentImagesWired = viewModel.recentImagesWired,
                            onSelectRecentImage = onSelectRecentImage,
                            onApplyRecentImagePrompt = onApplyRecentImagePrompt,
                            recentImageFeedback = recentImageFeedback,
                            recentPromptCandidate = recentPromptCandidate,
                        )
                        VideoRunStatusSection(
                            viewModel = viewModel,
                            showTechnicalIds = false,
                            onRerollSeed = {
                                promptNotice = null
                                viewModel.rerollSeedAndSubmit(handleSubmitResult)
                            },
                        )
                        VideoRecentRunsSection(viewModel, showTechnicalIds = false)
                    } else {
                        AdvancedSubTabRow(
                            selected = advancedSubTab,
                            onSelect = viewModel::setAdvancedSubTab,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        if (advancedSubTab == VideoWorkspaceViewModel.AdvancedSubTab.PARAMS) {
                            VideoCloudConfigCard(
                                config = cloudConfig,
                                models = cloudModels,
                                modelsLoading = cloudModelsLoading,
                                probeResult = cloudProbeResult,
                                probing = cloudProbing,
                                initiallyExpanded = false,
                                onSelectProtocol = viewModel.cloudSettings::selectCloudProtocol,
                                onUpdateConfig = viewModel.cloudSettings::updateCloudConfig,
                                onFetchModels = viewModel.cloudSettings::refreshCloudModels,
                                onProbe = viewModel.cloudSettings::probeCloudConnection,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            VideoHybridDagPanel(
                                planResult = viewModel.currentDagPlan(),
                                targetOverrides = nodeTargetOverrides,
                                onSetNodeTarget = viewModel::setNodeExecutionTarget,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            EngineDecodeSettingsCard(
                                externalEngineEnabled = externalEngineEnabled,
                                onExternalEngineChange = viewModel::setExternalEngineEnabled,
                                fullVaeEnabled = fullVaeDecode,
                                onFullVaeChange = viewModel::setFullVaeDecode,
                                openClTeAuto = teBackend != "cpu",
                                onOpenClTeAutoChange = { enabled ->
                                    viewModel.setTeBackend(if (enabled) "auto" else "cpu")
                                },
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            MiniMaxH3AdvancedCard(
                                modelFamily = videoModelFamily,
                                recipe = miniMaxH3Recipe,
                                vaeMode = miniMaxH3VaeMode,
                                vaeBackend = miniMaxH3VaeBackend,
                                audioEnabled = miniMaxH3AudioEnabled,
                                width = miniMaxH3Width,
                                height = miniMaxH3Height,
                                frames = miniMaxH3Frames,
                                ditMode = miniMaxH3DitMode,
                                upscaleMode = miniMaxH3UpscaleMode,
                                faceRestoreEnabled = miniMaxH3FaceRestore,
                                rifeFactor = interpolationFactor,
                                isImageToVideo = mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO,
                                inputImageUri = inputImageUri,
                                endImageUri = miniMaxH3EndImageUri,
                                etaSeconds = if (videoModelFamily == "minimax_h3") viewModel.estimateCurrentEtaSeconds() else 0,
                                selectedStyleLoras = miniMaxH3StyleLoras,
                                assetState = miniMaxH3Assets,
                                assetsWired = viewModel.miniMaxH3AssetsWired,
                                onSelectFamily = viewModel::setVideoModelFamily,
                                onSelectRecipe = viewModel::setMiniMaxH3Recipe,
                                onSelectVaeMode = viewModel::setMiniMaxH3VaeMode,
                                onVaeNpuChange = { enabled ->
                                    viewModel.setMiniMaxH3VaeBackend(if (enabled) "htp" else "cpu")
                                },
                                onAudioEnabledChange = viewModel::setMiniMaxH3AudioEnabled,
                                onSelectResolution = viewModel::setMiniMaxH3Resolution,
                                onSelectFrames = viewModel::setMiniMaxH3Frames,
                                onSelectDitMode = viewModel::setMiniMaxH3DitMode,
                                onSelectUpscaleMode = viewModel::setMiniMaxH3UpscaleMode,
                                onFaceRestoreChange = viewModel::setMiniMaxH3FaceRestoreEnabled,
                                onSelectRifeFactor = viewModel::setInterpolationFactor,
                                onPickStartImage = {
                                    viewModel.switchTemplate(VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO)
                                    inputImagePicker.launch(arrayOf("image/*"))
                                },
                                onClearStartImage = { viewModel.setInputImage(null) },
                                onPickEndImage = { endImagePicker.launch(arrayOf("image/*")) },
                                onClearEndImage = { viewModel.setMiniMaxH3EndImageUri(null) },
                                onDeleteOptionalComponent = { id ->
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) { viewModel.deleteOptionalMiniMaxH3Component(id) }
                                        submitNotice = if (ok) optionalDeletedNotice else optionalDeleteMissingNotice
                                    }
                                },
                                onToggleStyleLora = viewModel::toggleMiniMaxH3StyleLora,
                                onRefreshAssets = viewModel::refreshMiniMaxH3Assets,
                                onDownloadAssets = viewModel::downloadMiniMaxH3Assets,
                                onCancelAssets = viewModel::cancelMiniMaxH3Assets,
                                modifier = Modifier.padding(top = 10.dp),
                            )
                            if (videoModelFamily == "minimax_h3" && (viewModel.recentImagesWired || recentImages.isNotEmpty())) {
                                VideoRecentImagesStrip(
                                    recentImages = recentImages,
                                    selectedUriString = inputImageUri,
                                    onSelectImage = onSelectRecentImage,
                                    onApplyImagePrompt = onApplyRecentImagePrompt,
                                    feedbackText = recentImageFeedback,
                                    promptApplyCandidate = recentPromptCandidate,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            VideoLoraManagerCard(
                                entries = loraCatalog,
                                selections = loraSelections,
                                activeFamily = videoModelFamily,
                                isFlash14b = miniMaxH3DitMode == "flash_14b" || miniMaxH3DitMode == "flash_14b_q6k",
                                statusMessage = loraStatusNotice,
                                onImportFile = { loraFilePicker.launch(arrayOf("*/*")) },
                                onScanDirectory = { loraDirPicker.launch(null) },
                                onDownloadUrl = { url ->
                                    scope.launch {
                                        loraStatusNotice = loraDownloadingNotice
                                        val res = withContext(Dispatchers.IO) { loraStore.importFromUrl(url) }
                                        when (res) {
                                            is com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore.ImportResult.Imported -> {
                                                reloadLoraCatalog()
                                                loraStatusNotice = context.getString(
                                                    R.string.video_workspace_screen_lora_downloaded,
                                                    res.entry.displayName,
                                                )
                                            }
                                            is com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore.ImportResult.Rejected -> {
                                                loraStatusNotice = res.reason
                                            }
                                        }
                                    }
                                },
                                onToggleEntry = { entry -> viewModel.toggleCustomLora(entry.id, entry.defaultWeight) },
                                onWeightChange = { id, w -> viewModel.setCustomLoraWeight(id, w) },
                                onInsertTriggerWords = { words ->
                                    val inputNode = viewModel.document().nodes.firstOrNull {
                                        it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId
                                    }
                                    if (inputNode != null) {
                                        val cur = (inputNode.params["prompt"] as? VideoNodeValue.TextValue)?.text.orEmpty()
                                        if (!cur.contains(words, ignoreCase = true)) {
                                            fillPrompt(listOf(cur.trim(), words).filter { it.isNotEmpty() }.joinToString(", "))
                                        }
                                    }
                                },
                                onUpdateTriggerWords = { id, words ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) { loraStore.updateCustomMetadata(id, triggerWords = words) }
                                        reloadLoraCatalog()
                                    }
                                },
                                onDeleteCustom = { id ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) { loraStore.deleteCustomLora(id) }
                                        viewModel.removeCustomLoraSelection(id)
                                        reloadLoraCatalog()
                                        loraStatusNotice = loraDeletedNotice
                                    }
                                },
                                onSwitchToQ4k31b = { viewModel.setMiniMaxH3DitMode("q4_k") },
                                modifier = Modifier.padding(top = 10.dp),
                            )
                            VideoModelAssetsSection(viewModel)
                            VideoRunStatusSection(
                                viewModel = viewModel,
                                onRerollSeed = {
                                    promptNotice = null
                                    viewModel.rerollSeedAndSubmit { result ->
                                        submitNotice = when (result) {
                                            is VideoSubmitResult.Admitted -> submitAdmittedNotice
                                            is VideoSubmitResult.Rejected -> context.getString(
                                                R.string.video_workspace_screen_submit_rejected,
                                                result.code.name,
                                                result.detail,
                                            )
                                        }
                                    }
                                },
                            )
                            VideoRecentRunsSection(viewModel)
                        } else {
                            VideoUsageGuideCard(modifier = Modifier.padding(top = 10.dp))
                            VideoPromptExamplesCard(
                                onUsePrompt = fillPrompt,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            promptNotice?.let { notice ->
                                Text(
                                    notice,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .testTag("video.prompt_fill_notice"),
                                )
                            }
                            if (mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO) {
                                InputImageRow(
                                    uri = inputImageUri,
                                    onPick = { inputImagePicker.launch(arrayOf("image/*")) },
                                    onClear = { viewModel.setInputImage(null) },
                                )
                                if (viewModel.recentImagesWired || recentImages.isNotEmpty()) {
                                    VideoRecentImagesStrip(
                                        recentImages = recentImages,
                                        selectedUriString = inputImageUri,
                                        onSelectImage = onSelectRecentImage,
                                        onApplyImagePrompt = onApplyRecentImagePrompt,
                                        feedbackText = recentImageFeedback,
                                        promptApplyCandidate = recentPromptCandidate,
                                        modifier = Modifier.padding(bottom = 6.dp),
                                    )
                                }
                            }
                            WorkflowImportRow(
                                importWired = viewModel.importWired,
                                onImport = { importPicker.launch(arrayOf("application/json", "text/json")) },
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                A11yLabeledControl(
                                    contentDescription = exportRecipeA11y,
                                    onClick = {
                                        pendingExportContent = com.muyuchat.core.video.contract.VideoRecipeCodec
                                            .encodeRecipeJson(viewModel.exportCurrentRecipe())
                                        exportRecipeLauncher.launch("workflow.mca-recipe.json")
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    McaButton(
                                        onClick = {
                                            pendingExportContent = com.muyuchat.core.video.contract.VideoRecipeCodec
                                                .encodeRecipeJson(viewModel.exportCurrentRecipe())
                                            exportRecipeLauncher.launch("workflow.mca-recipe.json")
                                        },
                                        style = McaButtonStyle.Outlined,
                                        modifier = Modifier.fillMaxWidth().testTag("video.export_recipe"),
                                    ) { Text(exportRecipeLabel) }
                                }
                                A11yLabeledControl(
                                    contentDescription = exportComfyApiA11y,
                                    onClick = {
                                        pendingExportContent = com.muyuchat.core.video.contract.VideoRecipeCodec
                                            .exportComfyApiJson(viewModel.exportCurrentRecipe())
                                        exportRecipeLauncher.launch("workflow_comfy_api.json")
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    McaButton(
                                        onClick = {
                                            pendingExportContent = com.muyuchat.core.video.contract.VideoRecipeCodec
                                                .exportComfyApiJson(viewModel.exportCurrentRecipe())
                                            exportRecipeLauncher.launch("workflow_comfy_api.json")
                                        },
                                        style = McaButtonStyle.Outlined,
                                        modifier = Modifier.fillMaxWidth().testTag("video.export_comfy_api"),
                                    ) { Text(exportComfyApiLabel) }
                                }
                            }
                            submitNotice?.let { notice ->
                                Text(
                                    notice,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                            connectRejection?.let { rejection ->
                                Text(
                                    stringResource(R.string.video_workspace_screen_connect_rejected, rejection),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            AdvancedSection(viewModel)
                            RemoteWorkflowSection(
                                wired = viewModel.remoteWired,
                                state = remoteState,
                                onApplyRefinePreset = viewModel::applyRemoteRefinePreset,
                                onProbe = viewModel::probeRemote,
                                onSubmit = { baseUrl, apiKey, targetedCancel ->
                                    viewModel.submitRemote(baseUrl, apiKey, targetedCancel) { result ->
                                        submitNotice = when (result) {
                                            is VideoSubmitResult.Admitted -> remoteSubmitAdmittedNotice
                                            is VideoSubmitResult.Rejected -> context.getString(
                                                R.string.video_workspace_screen_remote_submit_rejected,
                                                result.code.name,
                                                result.detail,
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }

    val sheetNode = selectedNodeId?.let { id -> document.node(id) }
    if (sheetNode != null) {
        VideoNodeSheet(
            node = sheetNode,
            issues = viewModel.issues().filter { it.nodeId == sheetNode.nodeId },
            viewModel = viewModel,
            onDismiss = { viewModel.selectNode(null) },
        )
    }

    VideoLibraryHost(
        viewModel = viewModel,
        visible = showLibrary,
        onDismiss = { showLibrary = false },
    )

    if (importState !is ImportUiState.Idle) {
        val jumpToRemoteSection: () -> Unit = {
            viewModel.dismissImport()
            viewModel.setViewMode(VideoWorkspaceViewModel.ViewMode.ADVANCED)
            viewModel.setAdvancedSubTab(VideoWorkspaceViewModel.AdvancedSubTab.WORKFLOW)
            scope.launch {
                scrollState.animateScrollTo(scrollState.maxValue)
            }
        }
        VideoImportDialog(
            state = importState,
            loraCatalog = loraCatalog,
            onBindLocalLora = { loraName, entry, weight ->
                viewModel.bindImportedLora(loraName, entry, weight)
                loraStatusNotice = context.getString(
                    R.string.video_workspace_screen_lora_paired,
                    loraName,
                    entry.displayName,
                    weight,
                )
            },
            onSkipLora = { loraName ->
                viewModel.skipImportedLora(loraName)
                loraStatusNotice = context.getString(
                    R.string.video_workspace_screen_lora_skipped,
                    loraName,
                )
            },
            onImportLoraFile = { loraFilePicker.launch(arrayOf("*/*")) },
            remoteWired = viewModel.remoteWired,
            onOpenRemoteFromPreview = {
                viewModel.saveImportedRevision { jumpToRemoteSection() }
            },
            onOpenRemoteFromSaved = jumpToRemoteSection,
            onSave = { viewModel.saveImportedRevision() },
            onDismiss = viewModel::dismissImport,
        )
    }

    pendingLongRunEtaSec?.let { etaSec ->
        MiniMaxH3LongRunConfirmDialog(
            etaSeconds = etaSec,
            onConfirm = { dontAskAgain ->
                if (dontAskAgain) viewModel.setMiniMaxH3LongRunConfirmDismissed(true)
                pendingLongRunEtaSec = null
                promptNotice = null
                viewModel.submit { result ->
                    submitNotice = when (result) {
                        is VideoSubmitResult.Admitted -> {
                            if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                                scope.launch { scrollState.animateScrollTo(scrollState.maxValue) }
                            }
                            submitAdmittedNotice
                        }
                        is VideoSubmitResult.Rejected -> context.getString(
                            R.string.video_workspace_screen_submit_rejected,
                            result.code.name,
                            result.detail,
                        )
                    }
                }
            },
            onDismiss = { pendingLongRunEtaSec = null },
        )
    }
}

@Composable
private fun AdvancedSubTabRow(
    selected: VideoWorkspaceViewModel.AdvancedSubTab,
    onSelect: (VideoWorkspaceViewModel.AdvancedSubTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val paramsLabel = stringResource(R.string.video_workspace_screen_advanced_tab_params)
    val paramsA11y = stringResource(R.string.video_workspace_screen_advanced_tab_params_a11y)
    val workflowLabel = stringResource(R.string.video_workspace_screen_advanced_tab_workflow)
    val workflowA11y = stringResource(R.string.video_workspace_screen_advanced_tab_workflow_a11y)
    Row(
        modifier = modifier.fillMaxWidth().testTag("video.advanced_subtabs"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        A11yLabeledControl(
            contentDescription = paramsA11y,
            onClick = { onSelect(VideoWorkspaceViewModel.AdvancedSubTab.PARAMS) },
            modifier = Modifier.weight(1f),
        ) {
            McaButton(
                onClick = { onSelect(VideoWorkspaceViewModel.AdvancedSubTab.PARAMS) },
                style = if (selected == VideoWorkspaceViewModel.AdvancedSubTab.PARAMS) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                modifier = Modifier.fillMaxWidth().testTag("video.advanced_tab_params"),
            ) { Text(paramsLabel) }
        }
        A11yLabeledControl(
            contentDescription = workflowA11y,
            onClick = { onSelect(VideoWorkspaceViewModel.AdvancedSubTab.WORKFLOW) },
            modifier = Modifier.weight(1f),
        ) {
            McaButton(
                onClick = { onSelect(VideoWorkspaceViewModel.AdvancedSubTab.WORKFLOW) },
                style = if (selected == VideoWorkspaceViewModel.AdvancedSubTab.WORKFLOW) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                modifier = Modifier.fillMaxWidth().testTag("video.advanced_tab_workflow"),
            ) { Text(workflowLabel) }
        }
    }
}

@Composable
private fun WorkflowImportRow(importWired: Boolean, onImport: () -> Unit) {
    val importLabel = stringResource(R.string.video_workspace_screen_workflow_import)
    val importUnwiredState =
        stringResource(R.string.video_workspace_screen_workflow_import_unwired_state)
    val importUnwiredHint = stringResource(R.string.video_workspace_screen_workflow_import_unwired_hint)
    Column(Modifier.fillMaxWidth()) {
        A11yLabeledControl(
            contentDescription = importLabel,
            stateDescription = if (!importWired) importUnwiredState else null,
            enabled = importWired,
            onClick = onImport,
            modifier = Modifier.fillMaxWidth(),
        ) {
            McaButton(
                onClick = onImport,
                style = McaButtonStyle.Outlined,
                enabled = importWired,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("video.import_open"),
                leadingIcon = {
                    Icon(
                        McaIcons.UploadFile,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S),
                    )
                },
            ) {
                Text(importLabel)
            }
        }
        if (!importWired) {
            Text(
                importUnwiredHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun TemplateModeRow(
    mode: VideoWorkspaceViewModel.TemplateMode,
    viewModel: VideoWorkspaceViewModel,
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val textToVideoLabel = stringResource(R.string.video_workspace_screen_mode_text_to_video)
    val imageToVideoLabel = stringResource(R.string.video_workspace_screen_mode_image_to_video)
    val trackShape = RoundedCornerShape(14.dp)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (softGlass) 0.40f else 0.56f),
        shape = trackShape,
        border = BorderStroke(
            McaHairline.Width,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.28f else 0.45f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeChip(
                label = textToVideoLabel,
                selected = mode == VideoWorkspaceViewModel.TemplateMode.TEXT_TO_VIDEO,
                onClick = { viewModel.switchTemplate(VideoWorkspaceViewModel.TemplateMode.TEXT_TO_VIDEO) },
                modifier = Modifier.weight(1f),
            )
            ModeChip(
                label = imageToVideoLabel,
                selected = mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO,
                onClick = { viewModel.switchTemplate(VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun InputImageRow(
    uri: String?,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val pickImageLabel = stringResource(R.string.video_workspace_screen_pick_input_image)
    val changeImageLabel = stringResource(R.string.video_workspace_screen_change_input_image)
    val removeImageDescription = stringResource(R.string.video_workspace_screen_remove_input_image)
    val removeLabel = stringResource(R.string.video_workspace_screen_remove)
    val requiredHint = stringResource(R.string.video_workspace_screen_input_image_required_hint)
    val selectedHint = stringResource(R.string.video_workspace_screen_input_image_selected_hint)
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            A11yLabeledControl(
                contentDescription = if (uri == null) pickImageLabel else changeImageLabel,
                onClick = onPick,
                modifier = Modifier.weight(1f),
            ) {
                McaButton(
                    onClick = onPick,
                    style = McaButtonStyle.Outlined,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("video.input_image_pick"),
                ) {
                    Text(if (uri == null) pickImageLabel else changeImageLabel)
                }
            }
            if (uri != null) {
                A11yLabeledControl(
                    contentDescription = removeImageDescription,
                    onClick = onClear,
                ) {
                    McaButton(
                        onClick = onClear,
                        style = McaButtonStyle.Text,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("video.input_image_clear"),
                    ) {
                        Text(removeLabel)
                    }
                }
            }
        }
        Text(
            if (uri == null) requiredHint else selectedHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
internal fun ModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val interaction = remember { MutableInteractionSource() }
    val selectedLabel = stringResource(R.string.video_workspace_screen_mode_chip_selected, label)
    val pillShape = RoundedCornerShape(11.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .mcaPressScale(interaction)
            .clip(pillShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                role = Role.Button,
                onClick = onClick,
            )
            .testTag("video.mode_chip")
            .semantics {
                contentDescription = if (selected) selectedLabel else label
                role = Role.Button
                this.selected = selected
            }
            .padding(vertical = 4.dp),
    ) {
        Surface(
            color = when {
                !selected -> Color.Transparent
                softGlass -> MaterialTheme.colorScheme.surfaceBright
                else -> MaterialTheme.colorScheme.surface
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            shape = pillShape,
            shadowElevation = if (selected && !softGlass) 1.dp else 0.dp,
            border = if (selected) {
                BorderStroke(
                    McaHairline.Width,
                    MaterialTheme.colorScheme.outlineVariant.copy(
                        alpha = if (softGlass) 0.34f else 0.42f,
                    ),
                )
            } else {
                null
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .then(
                    if (selected) {
                        Modifier.mcaSoftGlass(pillShape, McaSoftGlassTier.Pill, sampleBackdrop = false)
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = Color.Unspecified,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * One compact card for the engine and decode switches. It replaces the two full-width 16sp rows:
 * both settings stay visible together, separated by an inset hairline, with the same semantics,
 * test tags and honest trade-off lines as before.
 */
@Composable
private fun EngineDecodeSettingsCard(
    externalEngineEnabled: Boolean,
    onExternalEngineChange: (Boolean) -> Unit,
    fullVaeEnabled: Boolean,
    onFullVaeChange: (Boolean) -> Unit,
    openClTeAuto: Boolean,
    onOpenClTeAutoChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sectionTitle = stringResource(R.string.video_workspace_screen_engine_section_title)
    val changeScope = stringResource(R.string.video_workspace_screen_engine_change_scope)
    val defaultNotice = stringResource(R.string.video_workspace_screen_engine_default_notice)
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val cardShape = if (softGlass) McaShape.Card else McaShape.CardAction
    val containerColor = if (softGlass) {
        MaterialTheme.colorScheme.surface.copy(alpha = if (isDark) 0.78f else 0.84f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val border = if (softGlass) {
        mcaGlassCardBorder()
    } else {
        BorderStroke(McaHairline.Width, McaHairline.default())
    }
    Surface(
        color = containerColor,
        shape = cardShape,
        border = border,
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(cardShape, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.engine_settings"),
    ) {
        Column(Modifier.padding(vertical = 2.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    sectionTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    changeScope,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ExternalEngineRow(
                enabled = externalEngineEnabled,
                onCheckedChange = onExternalEngineChange,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                thickness = McaHairline.Width,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            FullVaeRow(
                enabled = fullVaeEnabled,
                onCheckedChange = onFullVaeChange,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                thickness = McaHairline.Width,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            OpenClTeRow(
                enabled = openClTeAuto,
                onCheckedChange = onOpenClTeAutoChange,
            )
            Text(
                defaultNotice,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 8.dp)
                    .testTag("video.experimental_notice"),
            )
        }
    }
}

/**
 * Decode-quality switch. Default OFF (TAEHV fast decode): toggling only changes the decoder frozen
 * into FUTURE submits; existing runs and retries keep the decoder recorded in their snapshot.
 */
@Composable
private fun OpenClTeRow(enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val titleLabel = stringResource(R.string.video_workspace_screen_opencl_te_title)
    val descriptionLabel = stringResource(R.string.video_workspace_screen_opencl_te_description)
    val onHint = stringResource(R.string.video_workspace_screen_opencl_te_on_hint)
    val offHint = stringResource(R.string.video_workspace_screen_opencl_te_off_hint)
    val onState = stringResource(R.string.video_workspace_screen_switch_on_default)
    val offState = stringResource(R.string.video_workspace_screen_switch_off)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("video.opencl_te_toggle")
            .semantics {
                contentDescription = descriptionLabel
                stateDescription = if (enabled) onState else offState
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                titleLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                if (enabled) onHint else offHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        McaSwitch(
            checked = enabled,
            onCheckedChange = null,
            modifier = Modifier.testTag("video.opencl_te_switch"),
        )
    }
}

@Composable
private fun FullVaeRow(enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val titleLabel = stringResource(R.string.video_workspace_screen_full_vae_title)
    val descriptionLabel = stringResource(R.string.video_workspace_screen_full_vae_description)
    val onHint = stringResource(R.string.video_workspace_screen_full_vae_on_hint)
    val offHint = stringResource(R.string.video_workspace_screen_full_vae_off_hint)
    val onState = stringResource(R.string.video_workspace_screen_switch_on_default)
    val offState = stringResource(R.string.video_workspace_screen_switch_off)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("video.full_vae_toggle")
            .semantics {
                contentDescription = descriptionLabel
                stateDescription = if (enabled) onState else offState
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                titleLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                if (enabled) onHint else offHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        McaSwitch(
            checked = enabled,
            onCheckedChange = null,
            modifier = Modifier.testTag("video.full_vae_switch"),
        )
    }
}

@Composable
private fun ExternalEngineRow(enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val titleLabel = stringResource(R.string.video_workspace_screen_external_engine_title)
    val descriptionLabel = stringResource(R.string.video_workspace_screen_external_engine_description)
    val onHint = stringResource(R.string.video_workspace_screen_external_engine_on_hint)
    val offHint = stringResource(R.string.video_workspace_screen_external_engine_off_hint)
    val onState = stringResource(R.string.video_workspace_screen_switch_on_default)
    val offState = stringResource(R.string.video_workspace_screen_switch_off)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("video.external_engine_toggle")
            .semantics {
                contentDescription = descriptionLabel
                stateDescription = if (enabled) onState else offState
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                titleLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                if (enabled) onHint else offHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        McaSwitch(
            checked = enabled,
            onCheckedChange = null,
            modifier = Modifier.testTag("video.external_engine_switch"),
        )
    }
}

@Composable
private fun AdvancedSection(viewModel: VideoWorkspaceViewModel) {
    VideoGraphCanvas(
        viewModel = viewModel,
        modifier = Modifier.fillMaxWidth().height(520.dp),
    )
}
