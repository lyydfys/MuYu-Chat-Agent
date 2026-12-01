package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.agent.workspace.AgentApprovalUi
import com.muyuchat.feature.agent.workspace.R

/**
 * Inline approval entry in the conversation. It shows the real bound request (tool, action,
 * bounded targets, source, expiry and approval identity) and opens the one-shot sheet; it never
 * offers a persistent decision itself.
 */
@Composable
internal fun AgentInlineApprovalCard(approval: AgentApprovalUi, onOpenApproval: () -> Unit) {
    // Every label of this card is read here, at the top of the composable, so the text arguments and
    // the guarded target blocks below never perform a lookup inside a lambda or a modifier chain.
    val requestTitle = stringResource(R.string.agent_approval_card_request_title)
    val viewApprovalAction = stringResource(R.string.agent_approval_card_action_view_approval)
    val principalMissing = stringResource(R.string.agent_approval_card_principal_missing)
    val sourceLine = stringResource(
        R.string.agent_approval_card_source,
        agentToolSourceLabel(approval.source)
    )
    val bindingLine = stringResource(
        R.string.agent_approval_card_binding,
        approval.approvalIdShort,
        approval.principal ?: principalMissing
    )
    val noStructuredDetails = stringResource(R.string.agent_approval_card_no_structured_details)
    val firstReadTarget = approval.readTargets.firstOrNull()
    val readTargetLine = if (firstReadTarget == null) {
        null
    } else {
        stringResource(R.string.agent_approval_card_read_target, firstReadTarget)
    }
    val firstWriteTarget = approval.writeTargets.firstOrNull()
    val writeTargetLine = if (firstWriteTarget == null) {
        null
    } else {
        stringResource(R.string.agent_approval_card_write_target, firstWriteTarget)
    }
    val firstNetworkTarget = approval.networkTargets.firstOrNull()
    val networkTargetLine = if (firstNetworkTarget == null) {
        null
    } else {
        stringResource(R.string.agent_approval_card_network_target, firstNetworkTarget)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("agent.approval.inline"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = requestTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = agentApprovalStatusLabel(approval.statusCode, approval.statusLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = approval.toolLabel ?: approval.toolAction,
                style = MaterialTheme.typography.bodyLarge,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = approval.expiresText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            readTargetLine?.let { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            writeTargetLine?.let { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            networkTargetLine?.let { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = bindingLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!approval.hasStructuredDetails) {
                Text(
                    text = noStructuredDetails,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = onOpenApproval,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(viewApprovalAction)
                }
            }
        }
    }
}
