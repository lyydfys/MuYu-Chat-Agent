package com.muyuchat.feature.video.workspace.ui

import android.content.Intent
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
import com.muyuchat.core.video.contract.VideoNode
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoSubmitResult
import com.muyuchat.core.video.contract.VideoWorkflowIssue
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
    var submitNotice by remember { mutableStateOf<String?>(null) }
    var promptNotice by remember { mutableStateOf<String?>(null) }
    var showLibrary by rememberSaveable { mutableStateOf(false) }
    val document = viewModel.document()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Text that the non-composable scopes below cannot read themselves (launcher callbacks, the
    // submit callbacks and the semantics blocks); composable scopes read their resources in place.
    val promptFilledNotice = stringResource(R.string.video_workspace_screen_prompt_filled)
    val promptNoTextNodeNotice = stringResource(R.string.video_workspace_screen_prompt_no_text_node)
    val promptFilledEditableNotice =
        stringResource(R.string.video_workspace_screen_prompt_filled_editable)
    val importCannotOpenError = stringResource(R.string.video_workspace_screen_import_cannot_open)
    val submitAdmittedNotice = stringResource(R.string.video_workspace_screen_submit_admitted)
    val remoteSubmitAdmittedNotice =
        stringResource(R.string.video_workspace_screen_remote_submit_admitted)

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
                viewModel.previewWorkflowApi(json, fileName)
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
    }
    val inputImageUri by viewModel.inputImageUri.collectAsStateWithLifecycle()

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
                            }
                            Spacer(Modifier.weight(1f))
                            val generate: () -> Unit = {
                                viewModel.submit { result ->
                                    submitNotice = when (result) {
                                        is VideoSubmitResult.Admitted -> submitAdmittedNotice
                                        is VideoSubmitResult.Rejected -> context.getString(
                                            R.string.video_workspace_screen_submit_rejected,
                                            result.code.name,
                                            result.detail,
                                        )
                                    }
                                }
                            }
                            val generateLabel = stringResource(
                                if (viewModel.executionWired) R.string.video_workspace_screen_generate
                                else R.string.video_workspace_screen_generate_unwired,
                            )
                            A11yLabeledControl(
                                contentDescription = stringResource(
                                    if (viewModel.executionWired) R.string.video_workspace_screen_generate_video
                                    else R.string.video_workspace_screen_generate_video_unwired,
                                ),
                                stateDescription = if (viewModel.executionWired) {
                                    null
                                } else {
                                    stringResource(R.string.video_workspace_screen_execution_unwired_state)
                                },
                                onClick = generate,
                            ) {
                                McaButton(
                                    onClick = generate,
                                    style = McaButtonStyle.Primary,
                                    modifier = Modifier.heightIn(min = 48.dp),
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
                    EngineDecodeSettingsCard(
                        externalEngineEnabled = externalEngineEnabled,
                        onExternalEngineChange = viewModel::setExternalEngineEnabled,
                        fullVaeEnabled = fullVaeDecode,
                        onFullVaeChange = viewModel::setFullVaeDecode,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    VideoModelAssetsSection(viewModel)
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
                    VideoRecentRunsSection(viewModel)
                    if (mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO) {
                        InputImageRow(
                            uri = inputImageUri,
                            onPick = { inputImagePicker.launch(arrayOf("image/*")) },
                            onClear = { viewModel.setInputImage(null) },
                        )
                    }
                    WorkflowImportRow(
                        importWired = viewModel.importWired,
                        onImport = { importPicker.launch(arrayOf("application/json", "text/json")) },
                    )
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

                    if (viewMode == VideoWorkspaceViewModel.ViewMode.SIMPLIFIED) {
                        Text(
                            stringResource(R.string.video_workspace_screen_chain_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .testTag("video.chain_title"),
                        )
                        SimplifiedChainSection(viewModel)
                    } else {
                        AdvancedSection(viewModel)
                    }

                    VideoRunStatusSection(viewModel)
                    RemoteWorkflowSection(
                        wired = viewModel.remoteWired,
                        state = remoteState,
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
        VideoImportDialog(
            state = importState,
            onSave = viewModel::saveImportedRevision,
            onDismiss = viewModel::dismissImport,
        )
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
    modifier: Modifier = Modifier,
) {
    val sectionTitle = stringResource(R.string.video_workspace_screen_engine_section_title)
    val changeScope = stringResource(R.string.video_workspace_screen_engine_change_scope)
    val defaultNotice = stringResource(R.string.video_workspace_screen_engine_default_notice)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.CardAction,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.CardAction, McaSoftGlassTier.Regular, sampleBackdrop = false)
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
 * Decode-quality switch. Default ON: toggling only changes the decoder frozen into FUTURE submits;
 * existing runs and retries keep the decoder recorded in their snapshot.
 */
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
private fun SimplifiedChainSection(viewModel: VideoWorkspaceViewModel) {
    val document = viewModel.document()
    val issues = viewModel.issues()
    Column(Modifier.padding(top = 2.dp)) {
        VideoNodePresentations.simplifiedChainOrder.forEach { type ->
            document.nodes.filter { it.typeId == type.typeId }.forEach { node ->
                NodeChainRow(
                    node = node,
                    issues = issues.filter { it.nodeId == node.nodeId },
                    onClick = { viewModel.selectNode(node.nodeId) },
                )
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

@Composable
private fun NodeChainRow(
    node: VideoNode,
    issues: List<VideoWorkflowIssue>,
    onClick: () -> Unit,
) {
    val hasIssues = issues.isNotEmpty()
    val nodeLabel = VideoNodePresentations.labelOf(node.typeId)
    val nodeSummary = VideoNodePresentations.summaryOf(node)
    // Both parts are composed here: `Modifier.semantics` is not a composable scope.
    val rowDescription = stringResource(
        R.string.video_workspace_screen_chain_row_description,
        nodeLabel,
        nodeSummary,
    )
    val rowIssues = stringResource(R.string.video_workspace_screen_chain_row_issues, issues.size)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp)
            .testTag("video.chain_row")
            .semantics {
                contentDescription = if (hasIssues) rowDescription + rowIssues else rowDescription
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    nodeLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (hasIssues) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "!",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Text(
                nodeSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            McaIcons.Forward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun AdvancedSection(viewModel: VideoWorkspaceViewModel) {
    VideoGraphCanvas(
        viewModel = viewModel,
        modifier = Modifier.fillMaxWidth().height(520.dp),
    )
}
