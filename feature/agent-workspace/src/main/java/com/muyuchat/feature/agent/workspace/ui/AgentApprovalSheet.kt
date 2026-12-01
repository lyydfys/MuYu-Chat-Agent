package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.agent.contract.AgentApprovalDecision
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.agent.workspace.AgentApprovalUi
import com.muyuchat.feature.agent.workspace.AgentOverwriteUi
import com.muyuchat.feature.agent.workspace.R
import com.muyuchat.core.designsystem.McaIconSize

/**
 * One-shot approval sheet in the DSH conversation language. The middle section scrolls inside a
 * 28dp sheet, the deny/allow actions stay pinned and reachable, and nothing requests initial
 * focus, so the destructive allow action is never the default focus target.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentApprovalSheet(
    approval: AgentApprovalUi,
    inFlight: Boolean,
    errorMessage: String?,
    onDecision: (AgentApprovalDecision) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val expiredWarning = stringResource(R.string.agent_approval_sheet_expired)
    val scopeResourcesLabel = stringResource(R.string.agent_approval_sheet_scope_resources)
    val readTargetsLabel = stringResource(R.string.agent_approval_sheet_targets_read)
    val writeTargetsLabel = stringResource(R.string.agent_approval_sheet_targets_write)
    val networkTargetsLabel = stringResource(R.string.agent_approval_sheet_targets_network)
    val noStructuredDetailsNote = stringResource(R.string.agent_approval_sheet_no_structured_details)
    val denyLabel = stringResource(R.string.agent_approval_sheet_action_deny)
    val allowOnceLabel = stringResource(R.string.agent_approval_sheet_action_allow_once)
    val laterLabel = stringResource(R.string.agent_approval_sheet_action_later)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = 20.dp)
                .testTag("agent.approval.sheet")
        ) {
            ApprovalHeader(approval)
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                if (approval.expired) {
                    ApprovalWarningCard(expiredWarning)
                    Spacer(Modifier.height(10.dp))
                }
                approval.scopeSummary?.let { scope ->
                    ApprovalGroupCard(scopeResourcesLabel, listOf(scope))
                    Spacer(Modifier.height(10.dp))
                }
                ApprovalGroupCard(readTargetsLabel, approval.readTargets)
                ApprovalGroupCard(writeTargetsLabel, approval.writeTargets)
                ApprovalGroupCard(networkTargetsLabel, approval.networkTargets)
                approval.overwrite?.let { overwrite ->
                    Spacer(Modifier.height(10.dp))
                    OverwriteCard(overwrite)
                }
                approval.argumentsSummary?.let { arguments ->
                    Spacer(Modifier.height(10.dp))
                    ApprovalArgumentsCard(
                        arguments = arguments,
                        truncated = approval.argumentsTruncated
                    )
                }
                if (!approval.hasStructuredDetails) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = noStructuredDetailsNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(10.dp))
                ApprovalBoundIdentityCard(approval)
                Spacer(Modifier.height(10.dp))
                ApprovalFrozenBindingCard(approval)
                if (errorMessage != null) {
                    Spacer(Modifier.height(10.dp))
                    ApprovalWarningCard(errorMessage)
                }
                Spacer(Modifier.height(12.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                McaButton(
                    style = McaButtonStyle.Outlined,
                    shape = ButtonDefaults.outlinedShape,
                    onClick = { onDecision(AgentApprovalDecision.DENY) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("agent.approval.deny"),
                    enabled = !inFlight && approval.actionable
                ) {
                    Text(denyLabel)
                }
                McaButton(
                    style = McaButtonStyle.Primary,
                    shape = ButtonDefaults.shape,
                    onClick = { onDecision(AgentApprovalDecision.ALLOW_ONCE) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("agent.approval.allowOnce"),
                    enabled = !inFlight && approval.actionable
                ) {
                    Text(allowOnceLabel)
                }
            }
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp)
                    .padding(bottom = 8.dp)
            ) {
                Text(laterLabel)
            }
        }
    }
}

@Composable
private fun ApprovalHeader(approval: AgentApprovalUi) {
    val requestTitle = stringResource(R.string.agent_approval_sheet_request_title)
    val sourceLine = stringResource(
        R.string.agent_approval_sheet_source,
        agentToolSourceLabel(approval.source)
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(42.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = McaIcons.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(McaIconSize.M)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = requestTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = approval.toolLabel ?: approval.toolAction,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            approval.actionLabel?.takeIf { it != approval.toolLabel }?.let { action ->
                Text(
                    text = action,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = sourceLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("agent.approval.source")
            )
            Text(
                text = "${agentApprovalStatusLabel(approval.statusCode, approval.statusLabel)} · ${approval.expiresText}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ApprovalGroupCard(label: String, targets: List<String>) {
    if (targets.isEmpty()) return
    Spacer(Modifier.height(10.dp))
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            targets.forEach { target ->
                Text(
                    text = target,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(vertical = 1.dp)
                )
            }
        }
    }
}

@Composable
private fun OverwriteCard(overwrite: AgentOverwriteUi) {
    val overwriteTitle = stringResource(R.string.agent_approval_sheet_overwrite_title)
    val notProvided = stringResource(R.string.agent_approval_sheet_value_not_provided)
    val newFileLabel = stringResource(R.string.agent_approval_sheet_overwrite_new_file)
    val beforeLabel = stringResource(R.string.agent_approval_sheet_overwrite_before)
    val afterLabel = stringResource(R.string.agent_approval_sheet_overwrite_after)
    val boundPath = overwrite.path
    val pathLine = if (boundPath == null) {
        null
    } else {
        stringResource(R.string.agent_approval_sheet_overwrite_path, boundPath)
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = overwriteTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (pathLine != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = pathLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(6.dp))
            OverwriteHashLine(beforeLabel, overwrite.beforeHash ?: newFileLabel)
            OverwriteHashLine(afterLabel, overwrite.afterHash ?: notProvided)
        }
    }
}

@Composable
private fun OverwriteHashLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ApprovalArgumentsCard(arguments: String, truncated: Boolean) {
    val argumentsTitle = stringResource(R.string.agent_approval_sheet_arguments_title)
    val truncatedNote = stringResource(R.string.agent_approval_sheet_arguments_truncated)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = argumentsTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            SelectionContainer {
                Text(
                    text = arguments,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (truncated) {
                Text(
                    text = truncatedNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ApprovalBoundIdentityCard(approval: AgentApprovalUi) {
    val identityTitle = stringResource(R.string.agent_approval_sheet_identity_title)
    val notProvided = stringResource(R.string.agent_approval_sheet_value_not_provided)
    val identityLine = stringResource(
        R.string.agent_approval_sheet_identity_line,
        approval.principal ?: notProvided,
        approval.approvalIdShort
    )
    val invocationLine = stringResource(
        R.string.agent_approval_sheet_invocation_line,
        approval.invocationIdShort,
        approval.runEpoch,
        approval.policyVersion
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier.testTag("agent.approval.binding")
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = identityTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = identityLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = invocationLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ApprovalFrozenBindingCard(approval: AgentApprovalUi) {
    val frozenTitle = stringResource(R.string.agent_approval_sheet_frozen_title)
    val argsSchemaLine = stringResource(
        R.string.agent_approval_sheet_frozen_args_schema_line,
        approval.argsHashShort,
        approval.schemaHashShort
    )
    val resourceLine = stringResource(
        R.string.agent_approval_sheet_frozen_resource_line,
        approval.resourceFingerprintShort,
        approval.policyVersion,
        approval.runEpoch
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = frozenTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = argsSchemaLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = resourceLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ApprovalWarningCard(message: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
