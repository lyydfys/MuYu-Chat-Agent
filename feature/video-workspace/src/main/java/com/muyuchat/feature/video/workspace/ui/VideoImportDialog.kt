package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.video.contract.VideoImportDiagnostic
import com.muyuchat.core.video.contract.VideoImportSeverity
import com.muyuchat.feature.video.workspace.ImportUiState
import com.muyuchat.feature.video.workspace.R

/**
 * API-format workflow import preview/save surface (V1-05).
 *
 * The dialog never upgrades a partial answer: diagnostics are listed verbatim with severity and
 * node/path anchors, a non-runnable document is explicitly "savable but not executable", and a
 * rejection keeps the port's code/detail visible. Only a [ImportUiState.Saved] carries a
 * revision id.
 *
 * All user-visible copy of this surface is owned by
 * `res/values/strings_videow_video_import_dialog.xml` with its `res/values-en` twin. Resources are
 * read through `stringResource` at the top of a composable and then handed to the dialog slots,
 * the event lambdas and the `Modifier.semantics` blocks, because none of those scopes can read a
 * resource by itself.
 *
 * The diagnostic list follows the same rule: its severity label, node/path anchors and summary
 * counts are rendered here from the contract's [VideoImportSeverity] enum plus the diagnostic's
 * `nodeId` / `path` / `message` fields. No branch of this surface reads displayed text, so an
 * English build keeps the anchors, the counts and the per-severity colour, and the port's own
 * `message` stays verbatim in whatever language it reported.
 */
@Composable
internal fun VideoImportDialog(
    state: ImportUiState,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state is ImportUiState.Idle) return
    val fileName = when (state) {
        is ImportUiState.Idle -> null
        is ImportUiState.Previewing -> state.fileName
        is ImportUiState.Preview -> state.fileName
        is ImportUiState.Rejected -> state.fileName
        is ImportUiState.Saving -> state.fileName
        is ImportUiState.Saved -> state.fileName
    }
    val saving = state is ImportUiState.Saving

    // Every string is resolved here, in the composable scope, and only referenced afterwards:
    // the confirm/dismiss slots and the semantics lambdas below are plain lambdas.
    val titleText = when (state) {
        is ImportUiState.Previewing -> stringResource(R.string.video_import_dialog_title_previewing)
        is ImportUiState.Preview -> stringResource(R.string.video_import_dialog_title_preview)
        is ImportUiState.Rejected -> if (state.code != null) {
            stringResource(R.string.video_import_dialog_title_rejected)
        } else {
            stringResource(R.string.video_import_dialog_title_failed)
        }
        is ImportUiState.Saving -> stringResource(R.string.video_import_dialog_save_action)
        is ImportUiState.Saved -> stringResource(R.string.video_import_dialog_title_saved)
        is ImportUiState.Idle -> ""
    }
    val cancelLabel = stringResource(R.string.video_import_dialog_cancel)
    val cancelDescription = stringResource(R.string.video_import_dialog_cancel_a11y)
    val saveLabel = stringResource(R.string.video_import_dialog_save)
    val saveDescription = stringResource(R.string.video_import_dialog_save_action)
    val savingLabel = stringResource(R.string.video_import_dialog_saving)
    val savingDescription = stringResource(R.string.video_import_dialog_saving_a11y)
    val closeLabel = stringResource(R.string.video_import_dialog_close)
    val closeDescription = stringResource(R.string.video_import_dialog_close_a11y)
    val savingNotRunnableNote = stringResource(R.string.video_import_dialog_saved_not_runnable_note)

    val dismissAction: (@Composable () -> Unit)? = if (state is ImportUiState.Preview) {
        {
            A11yLabeledControl(
                contentDescription = cancelDescription,
                onClick = onDismiss,
            ) {
                McaButton(
                    onClick = onDismiss,
                    style = McaButtonStyle.Text,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(cancelLabel)
                }
            }
        }
    } else {
        null
    }
    McaDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        modifier = Modifier.testTag("video.import_dialog"),
        title = { Text(titleText) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (fileName != null) {
                    Text(
                        stringResource(R.string.video_import_dialog_file_name, fileName),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                when (state) {
                    is ImportUiState.Idle -> Unit
                    is ImportUiState.Previewing -> PreviewingBody()
                    is ImportUiState.Preview -> PreviewBody(
                        runnable = state.runnable,
                        diagnostics = state.diagnostics,
                    )

                    is ImportUiState.Saving -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                savingLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.semantics { contentDescription = savingDescription },
                            )
                        }
                        state.diagnostics.takeIf { it.isNotEmpty() }?.let { diagnostics ->
                            Spacer(Modifier.height(8.dp))
                            DiagnosticList(diagnostics)
                        }
                        if (!state.runnable) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                savingNotRunnableNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    is ImportUiState.Rejected -> RejectedBody(state)
                    is ImportUiState.Saved -> SavedBody(
                        revisionId = state.revisionId.value,
                        runnable = state.runnable,
                        diagnostics = state.diagnostics,
                    )
                }
            }
        },
        confirmButton = {
            when (state) {
                is ImportUiState.Preview -> A11yLabeledControl(
                    contentDescription = saveDescription,
                    onClick = onSave,
                ) {
                    McaButton(
                        onClick = onSave,
                        style = McaButtonStyle.Primary,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("video.import_save"),
                    ) {
                        Text(saveLabel)
                    }
                }

                is ImportUiState.Saving -> A11yLabeledControl(
                    contentDescription = saveDescription,
                    stateDescription = savingLabel,
                    enabled = false,
                    onClick = {},
                ) {
                    McaButton(
                        onClick = {},
                        style = McaButtonStyle.Primary,
                        enabled = true,
                        loading = true,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(saveLabel)
                    }
                }

                is ImportUiState.Saved, is ImportUiState.Rejected -> A11yLabeledControl(
                    contentDescription = closeDescription,
                    onClick = onDismiss,
                ) {
                    McaButton(
                        onClick = onDismiss,
                        style = McaButtonStyle.Text,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(closeLabel)
                    }
                }

                is ImportUiState.Previewing -> A11yLabeledControl(
                    contentDescription = cancelDescription,
                    onClick = onDismiss,
                ) {
                    McaButton(
                        onClick = onDismiss,
                        style = McaButtonStyle.Text,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(cancelLabel)
                    }
                }

                is ImportUiState.Idle -> Unit
            }
        },
        dismissButton = dismissAction,
    )
}

@Composable
private fun PreviewingBody() {
    val message = stringResource(R.string.video_import_dialog_previewing_body)
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun PreviewBody(
    runnable: Boolean,
    diagnostics: List<VideoImportDiagnostic>,
) {
    val statusLabel = stringResource(
        if (runnable) R.string.video_import_dialog_runnable else R.string.video_import_dialog_not_runnable,
    )
    val statusDescription = stringResource(
        if (runnable) {
            R.string.video_import_dialog_runnable_a11y
        } else {
            R.string.video_import_dialog_not_runnable_a11y
        },
    )
    val detail = stringResource(
        if (runnable) {
            R.string.video_import_dialog_runnable_detail
        } else {
            R.string.video_import_dialog_not_runnable_detail
        },
    )
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (runnable) McaIcons.CheckCircle else McaIcons.Warning,
                contentDescription = null,
                tint = if (runnable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(McaIconSize.M),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                statusLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .testTag("video.import_runnable")
                    .semantics {
                        contentDescription = statusDescription
                    },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Spacer(Modifier.height(8.dp))
        DiagnosticList(diagnostics)
    }
}

@Composable
private fun RejectedBody(state: ImportUiState.Rejected) {
    val errorCode = state.code?.name
    val header = if (errorCode != null) {
        stringResource(R.string.video_import_dialog_error_code, errorCode)
    } else {
        stringResource(R.string.video_import_dialog_read_failed)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                McaIcons.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(McaIconSize.M),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                header,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        state.detail?.let { detail ->
            Spacer(Modifier.height(6.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("video.import_error"),
            )
        }
        if (state.diagnostics.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            DiagnosticList(state.diagnostics)
        }
    }
}

@Composable
private fun SavedBody(
    revisionId: String,
    runnable: Boolean,
    diagnostics: List<VideoImportDiagnostic>,
) {
    val savedLine = stringResource(R.string.video_import_dialog_saved_revision, revisionId)
    val loadedDetail = stringResource(R.string.video_import_dialog_saved_detail)
    val notRunnableDetail = stringResource(R.string.video_import_dialog_saved_not_runnable_detail)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                McaIcons.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(McaIconSize.M),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                savedLine,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .testTag("video.import_saved")
                    .semantics { contentDescription = savedLine },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            loadedDetail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!runnable) {
            Spacer(Modifier.height(6.dp))
            Text(
                notRunnableDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (diagnostics.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            DiagnosticList(diagnostics)
        }
    }
}

@Composable
private fun DiagnosticList(diagnostics: List<VideoImportDiagnostic>) {
    val emptyText = stringResource(R.string.video_import_dialog_no_diagnostics)
    val summary = diagnosticSummary(diagnostics)
    Column(Modifier.fillMaxWidth()) {
        Text(
            summary,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("video.import_summary"),
        )
        if (diagnostics.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                emptyText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        diagnostics.forEach { diagnostic ->
            Spacer(Modifier.height(6.dp))
            Text(
                diagnosticLine(diagnostic),
                style = MaterialTheme.typography.bodySmall,
                color = when (diagnostic.severity) {
                    VideoImportSeverity.ERROR -> MaterialTheme.colorScheme.error
                    VideoImportSeverity.WARNING -> MaterialTheme.colorScheme.onSurface
                    VideoImportSeverity.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

/**
 * Summary line of the diagnostics block.
 *
 * The counts are taken from the contract's [VideoImportSeverity] enum and from the list length,
 * never from the localized [VideoImportDiagnostic.message], so the same numbers are reported in
 * every language. Only the surrounding copy is a resource.
 */
@Composable
private fun diagnosticSummary(diagnostics: List<VideoImportDiagnostic>): String {
    val separator = stringResource(R.string.video_import_dialog_summary_separator)
    val errorCount = diagnostics.count { it.severity == VideoImportSeverity.ERROR }
    val warningCount = diagnostics.count { it.severity == VideoImportSeverity.WARNING }
    val infoCount = diagnostics.count { it.severity == VideoImportSeverity.INFO }
    val parts = listOfNotNull(
        severityCountPart(VideoImportSeverity.ERROR, errorCount),
        severityCountPart(VideoImportSeverity.WARNING, warningCount),
        severityCountPart(VideoImportSeverity.INFO, infoCount),
    )
    return if (diagnostics.isEmpty()) {
        stringResource(R.string.video_import_dialog_summary_none)
    } else {
        stringResource(
            R.string.video_import_dialog_summary_total,
            diagnostics.size,
            parts.joinToString(separator),
        )
    }
}

/**
 * One `"N errors"`-shaped summary part, or null when that severity is absent.
 *
 * The presence check and the singular/plural choice are both driven by [count], a real number, so a
 * translation can own its own plural rule without changing this branch.
 */
@Composable
private fun severityCountPart(severity: VideoImportSeverity, count: Int): String? {
    if (count <= 0) return null
    val single = count == 1
    val resource = when (severity) {
        VideoImportSeverity.ERROR ->
            if (single) {
                R.string.video_import_dialog_summary_error_one
            } else {
                R.string.video_import_dialog_summary_error_many
            }

        VideoImportSeverity.WARNING ->
            if (single) {
                R.string.video_import_dialog_summary_warning_one
            } else {
                R.string.video_import_dialog_summary_warning_many
            }

        VideoImportSeverity.INFO ->
            if (single) {
                R.string.video_import_dialog_summary_info_one
            } else {
                R.string.video_import_dialog_summary_info_many
            }
    }
    return stringResource(resource, count)
}

/**
 * One diagnostic line: the severity label, the node/path anchors the contract carries, and the
 * port's message verbatim.
 *
 * The line shape is decided by the presence of the typed `nodeId` / `path` fields (and by the
 * [VideoImportSeverity] enum), never by matching words in the message, so a translated message
 * cannot change which line layout is used.
 */
@Composable
private fun diagnosticLine(diagnostic: VideoImportDiagnostic): String {
    val severityLabel = stringResource(
        when (diagnostic.severity) {
            VideoImportSeverity.ERROR -> R.string.video_import_dialog_severity_error
            VideoImportSeverity.WARNING -> R.string.video_import_dialog_severity_warning
            VideoImportSeverity.INFO -> R.string.video_import_dialog_severity_info
        },
    )
    val nodeId = diagnostic.nodeId
    val path = diagnostic.path
    val nodeAnchor = if (nodeId != null && nodeId.isNotBlank()) {
        stringResource(R.string.video_import_dialog_anchor_node, nodeId)
    } else {
        null
    }
    val pathAnchor = if (path != null && path.isNotBlank()) {
        stringResource(R.string.video_import_dialog_anchor_path, path)
    } else {
        null
    }
    val anchors = listOfNotNull(nodeAnchor, pathAnchor)
    val message = diagnostic.message
    return if (anchors.isEmpty()) {
        stringResource(R.string.video_import_dialog_line_bare, severityLabel, message)
    } else {
        val anchorSeparator = stringResource(R.string.video_import_dialog_anchor_separator)
        stringResource(
            R.string.video_import_dialog_line_anchored,
            severityLabel,
            anchors.joinToString(anchorSeparator),
            message,
        )
    }
}
