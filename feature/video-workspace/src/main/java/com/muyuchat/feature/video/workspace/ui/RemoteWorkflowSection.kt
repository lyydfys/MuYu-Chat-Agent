package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.RemoteUiState

/**
 * Explicit remote workflow action surface (V3-01). Nothing here switches backends automatically:
 * the user types an endpoint, probes it, then explicitly submits. The API key lives only in this
 * composition's memory (never SavedState/Room/logs); only the non-secret endpoint id is persisted.
 *
 * Copy lives in values/strings_videow_remote_workflow_section.xml; the remote state names, the failure
 * code and its detail arrive as values from the video owner and are wrapped, not re-formatted.
 */
@Composable
internal fun RemoteWorkflowSection(
    wired: Boolean,
    state: RemoteUiState,
    onApplyRefinePreset: ((com.muyuchat.feature.video.workspace.RemoteVideoRefinePreset) -> Boolean)? = null,
    onProbe: (baseUrl: String, apiKey: String?, allowTargetedCancel: Boolean) -> Unit,
    onSubmit: (baseUrl: String, apiKey: String?, allowTargetedCancel: Boolean) -> Unit,
) {
    var baseUrl by rememberSaveable { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var targetedCancel by rememberSaveable { mutableStateOf(false) }
    var refineFeedback by remember { mutableStateOf<String?>(null) }

    // Copy is resolved here, in the composable's own scope: the field labels, the state machine and
    // the click/semantics callbacks below only read these values, so no stringResource call sits in
    // a plain (non-composable) lambda.
    val title = stringResource(R.string.remote_workflow_section_title)
    val description = stringResource(R.string.remote_workflow_section_description)
    val refinePresetsLabel = stringResource(R.string.remote_workflow_section_refine_presets_label)
    val refine720pLabel = stringResource(R.string.remote_workflow_section_refine_720p)
    val refine1080pLabel = stringResource(R.string.remote_workflow_section_refine_1080p)
    val refine720pApplied = stringResource(R.string.remote_workflow_section_refine_720p_applied)
    val refine1080pApplied = stringResource(R.string.remote_workflow_section_refine_1080p_applied)
    val endpointLabel = stringResource(R.string.remote_workflow_section_endpoint_label)
    val apiKeyLabel = stringResource(R.string.remote_workflow_section_api_key_label)
    val statusIdle = stringResource(R.string.remote_workflow_section_status_idle)
    val statusUnwired = stringResource(R.string.remote_workflow_section_status_unwired)
    val statusProbing = stringResource(R.string.remote_workflow_section_status_probing)
    val statusAuthFailed = stringResource(R.string.remote_workflow_section_status_auth_failed)
    val targetedCancelAvailable = stringResource(R.string.remote_workflow_section_targeted_cancel_available)
    val targetedCancelUnavailable = stringResource(R.string.remote_workflow_section_targeted_cancel_unavailable)
    val probeLabel = stringResource(R.string.remote_workflow_section_probe)
    val probeDescription = stringResource(R.string.remote_workflow_section_probe_a11y)
    val submitLabel = stringResource(R.string.remote_workflow_section_submit)
    val submitDescription = stringResource(R.string.remote_workflow_section_submit_a11y)
    // The owner-reported code and its detail are runtime values, so the template wraps them verbatim
    // as positional arguments (%1$s / %2$s); the targeted-cancel word is a separate resource picked
    // by the capability flag, never string-concatenated here.
    val status = when (state) {
        RemoteUiState.Idle -> if (wired) statusIdle else statusUnwired
        RemoteUiState.Probing -> statusProbing
        is RemoteUiState.Ready -> stringResource(
            R.string.remote_workflow_section_status_ready,
            if (state.capabilities.supportsTargetedCancel) {
                targetedCancelAvailable
            } else {
                targetedCancelUnavailable
            },
        )
        RemoteUiState.AuthFailed -> statusAuthFailed
        is RemoteUiState.Failed -> stringResource(
            R.string.remote_workflow_section_status_failed,
            state.code,
            state.detail,
        )
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        if (onApplyRefinePreset != null) {
            Text(
                refinePresetsLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val apply720p: () -> Unit = {
                    if (onApplyRefinePreset(com.muyuchat.feature.video.workspace.RemoteVideoRefinePreset.REMOTE_720P_REFINE)) {
                        refineFeedback = refine720pApplied
                    }
                }
                A11yLabeledControl(
                    contentDescription = refine720pLabel,
                    onClick = apply720p,
                    modifier = Modifier.weight(1f),
                ) {
                    McaButton(
                        onClick = apply720p,
                        style = McaButtonStyle.Tonal,
                        modifier = Modifier.fillMaxWidth().testTag("video.remote_refine_720p"),
                    ) {
                        Text(refine720pLabel)
                    }
                }
                val apply1080p: () -> Unit = {
                    if (onApplyRefinePreset(com.muyuchat.feature.video.workspace.RemoteVideoRefinePreset.REMOTE_1080P_CINEMA)) {
                        refineFeedback = refine1080pApplied
                    }
                }
                A11yLabeledControl(
                    contentDescription = refine1080pLabel,
                    onClick = apply1080p,
                    modifier = Modifier.weight(1f),
                ) {
                    McaButton(
                        onClick = apply1080p,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier.fillMaxWidth().testTag("video.remote_refine_1080p"),
                    ) {
                        Text(refine1080pLabel)
                    }
                }
            }
            refineFeedback?.let { feedback ->
                Text(
                    feedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 6.dp).testTag("video.remote_refine_feedback"),
                )
            }
        }
        McaTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            label = { Text(endpointLabel) },
            singleLine = true,
            enabled = wired,
            modifier = Modifier.fillMaxWidth().testTag("video.remote_endpoint"))
        McaTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text(apiKeyLabel) },
            singleLine = true,
            enabled = wired,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("video.remote_api_key"))
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            A11yLabeledControl(
                contentDescription = probeDescription,
                stateDescription = status,
                enabled = wired,
                onClick = { onProbe(baseUrl, apiKey, targetedCancel) },
                modifier = Modifier.weight(1f),
            ) {
                McaButton(
                    onClick = { onProbe(baseUrl, apiKey, targetedCancel) },
                    style = McaButtonStyle.Outlined,
                    enabled = wired,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("video.remote_probe"),
                ) {
                    Text(probeLabel)
                }
            }
            A11yLabeledControl(
                contentDescription = submitDescription,
                stateDescription = status,
                enabled = wired,
                onClick = { onSubmit(baseUrl, apiKey, targetedCancel) },
                modifier = Modifier.weight(1f),
            ) {
                McaButton(
                    onClick = { onSubmit(baseUrl, apiKey, targetedCancel) },
                    style = McaButtonStyle.Tonal,
                    enabled = wired,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("video.remote_submit"),
                ) {
                    Text(submitLabel)
                }
            }
        }
        Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            color = if (state is RemoteUiState.Failed || state == RemoteUiState.AuthFailed) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
