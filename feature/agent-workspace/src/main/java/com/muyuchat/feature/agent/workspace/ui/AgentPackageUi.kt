package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.agent.workspace.AgentDeleteConfirmationUi
import com.muyuchat.feature.agent.workspace.AgentPackageOperationUi
import com.muyuchat.feature.agent.workspace.AgentWorkspaceStatus
import com.muyuchat.feature.agent.workspace.R

/** Quiet package-operation status line; progress is static text (no indeterminate animation). */
@Composable
internal fun AgentPackageStatusBanner(
    operation: AgentPackageOperationUi?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val current = operation ?: return
    // One lookup per status line, resolved once at the top of this composable so the when branches
    // and the null-coalescing fallback below stay free of resource lookups.
    val exportingText = stringResource(R.string.agent_package_ui_status_exporting)
    val importingText = stringResource(R.string.agent_package_ui_status_importing)
    val deletingText = stringResource(R.string.agent_package_ui_status_deleting)
    val failedFallbackText = stringResource(R.string.agent_package_ui_status_failed)
    when (current.status) {
        AgentWorkspaceStatus.PACKAGE_EXPORTING -> PackageProgressBanner(
            text = exportingText,
            modifier = modifier
        )

        AgentWorkspaceStatus.PACKAGE_IMPORTING -> PackageProgressBanner(
            text = importingText,
            modifier = modifier
        )

        AgentWorkspaceStatus.PACKAGE_DELETING -> PackageProgressBanner(
            text = deletingText,
            modifier = modifier
        )

        AgentWorkspaceStatus.PACKAGE_FAILED -> AgentInlineBanner(
            message = current.message ?: failedFallbackText,
            modifier = modifier,
            isError = true,
            onDismiss = onDismiss
        )

        else -> Unit
    }
}

@Composable
private fun PackageProgressBanner(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(top = 8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 48dp menu item; destructive actions carry the error colour but never request focus. */
@Composable
internal fun AgentPackageMenuItem(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    destructive: Boolean = false
) {
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                color = if (destructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
        },
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp)
    )
}

/**
 * Overflow toggle row. The check mark plus state description exposes the current filter state;
 * selecting it is never destructive.
 */
@Composable
internal fun AgentPackageToggleItem(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    // A semantics block is not a composable scope, so both state descriptions are resolved here at
    // the top of the composable and only the captured value is assigned inside the block.
    val checkedStateText = stringResource(R.string.agent_package_ui_toggle_state_on)
    val uncheckedStateText = stringResource(R.string.agent_package_ui_toggle_state_off)
    val stateText = if (checked) checkedStateText else uncheckedStateText
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        onClick = onClick,
        enabled = enabled,
        trailingIcon = {
            if (checked) {
                Icon(McaIcons.Check, contentDescription = null)
            }
        },
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics { stateDescription = stateText }
    )
}

/**
 * Delete confirmation. The cancel action is first in reading order and nothing requests initial
 * focus, so the destructive button is never the default focus target.
 */
@Composable
internal fun AgentDeleteTaskDialog(
    confirmation: AgentDeleteConfirmationUi,
    busy: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    // The dialog slots are non-composable lambdas of their own, so all five lines are resolved once
    // here at the top of the composable instead of inside the slots.
    val titleText = stringResource(R.string.agent_package_ui_delete_dialog_title)
    val bodyText = stringResource(R.string.agent_package_ui_delete_dialog_body)
    val busyText = stringResource(R.string.agent_package_ui_delete_dialog_busy)
    val cancelText = stringResource(R.string.agent_package_ui_delete_dialog_cancel)
    val confirmText = stringResource(R.string.agent_package_ui_delete_dialog_confirm)
    McaDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(titleText) },
        text = {
            Column {
                Text(
                    text = confirmation.goal,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = bodyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = busyText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        dismissButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(cancelText)
            }
        },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onConfirm,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(confirmText)
            }
        }
    )
}
