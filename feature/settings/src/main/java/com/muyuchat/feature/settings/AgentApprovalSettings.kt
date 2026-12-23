package com.muyuchat.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons

/**
 * The three approval tiers as the settings page shows them.
 *
 * This module cannot import `:app` (architecture Rule 14), and the persisted document is owned by
 * the app-side `AgentToolApprovalPolicyStore`. So the feature side carries only the *presentation*
 * identity — a stable [id] that both sides spell identically — plus the resources for the two
 * sentences a user needs to choose. The mapping from [id] to the real policy object lives in the
 * app module.
 *
 * [id] values are wire values: renaming one would silently reset every install to the default, so
 * they are asserted by a unit test rather than left to convention.
 *
 * Display copy is not stored here. An enum constructor runs outside composition and cannot call
 * `stringResource`, so each tier carries [titleRes] / [descriptionRes] and
 * [AgentApprovalSettingsCard] resolves them while composing. The copy lives in
 * `strings_sett_agent_approval_settings.xml` under `values` and `values-en`.
 */
enum class AgentApprovalPresetUi(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
    /**
     * English fallback label that only the app-side `AgentApprovalPolicyPresetsTest` reads, because
     * that test asserts a non-blank label of at most twelve characters on the enum itself. The card
     * never reads it: the rendered chip and the spoken tier name both come from [titleRes]. Retiring
     * the field means updating that test, which is a separate cross-module slice.
     */
    val title: String,
    /**
     * English fallback explanation read only by the same app-side test, which asserts every tier
     * has one and that they differ. The card renders [descriptionRes].
     */
    val description: String
) {
    /**
     * Every tool asks before it runs. This is the app-wide default and matches the behaviour of
     * every build that predates the policy, so an existing install sees no change until it picks
     * something else.
     */
    CAUTIOUS(
        id = "cautious",
        titleRes = R.string.agent_approval_settings_cautious_title,
        descriptionRes = R.string.agent_approval_settings_cautious_description,
        title = "Cautious",
        description = "Asks before every tool call; read-only tools run without a prompt because there is no action to approve."
    ),

    /**
     * Runs everything except actions that can cost money or reach outside the app: screen capture,
     * network access, terminal commands and any tool declaring an external side effect.
     */
    ASK_MONEY_ONLY(
        id = "ask_money_only",
        titleRes = R.string.agent_approval_settings_ask_money_only_title,
        descriptionRes = R.string.agent_approval_settings_ask_money_only_description,
        title = "Auto-review",
        description = "Read-only and routine tools run directly; actions that can cost money or reach outside the app still ask first."
    ),

    /** Never asks. Only for tasks where the user fully trusts the outcome. */
    AUTONOMOUS(
        id = "autonomous",
        titleRes = R.string.agent_approval_settings_autonomous_title,
        descriptionRes = R.string.agent_approval_settings_autonomous_description,
        title = "Full access",
        description = "Skips Agent tool prompts, including actions with external effects or costs."
    );

    companion object {
        /** Default shown when the stored document names an unknown or missing preset. */
        val DEFAULT: AgentApprovalPresetUi = CAUTIOUS

        /** Total mapping from a stored id to a tier; never throws, never returns null. */
        fun of(id: String?): AgentApprovalPresetUi =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * The "Agent 工具审批" card: one chip per tier plus the selected tier's explanation.
 *
 * Chips are used instead of a segmented control or radio group because the descriptions differ in
 * length and `FlowRow` keeps all three readable at large font scales, where a fixed-width row of
 * radios would clip the labels.
 */
@Composable
fun AgentApprovalSettingsCard(
    selected: AgentApprovalPresetUi,
    onSelect: (AgentApprovalPresetUi) -> Unit,
    modifier: Modifier = Modifier
) {
    var confirmFullAccess by remember(selected) { mutableStateOf(false) }
    if (confirmFullAccess) {
        McaDialog(
            onDismissRequest = { confirmFullAccess = false },
            title = { Text(stringResource(R.string.agent_approval_settings_confirm_title)) },
            text = { Text(stringResource(R.string.agent_approval_settings_autonomous_warning)) },
            confirmButton = {
                McaButton(style = McaButtonStyle.Destructive, onClick = {
                    confirmFullAccess = false
                    onSelect(AgentApprovalPresetUi.AUTONOMOUS)
                }) { Text(stringResource(R.string.agent_approval_settings_confirm)) }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text, onClick = { confirmFullAccess = false }) {
                    Text(stringResource(R.string.agent_approval_settings_cancel))
                }
            }
        )
    }
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RuntimeCardHeader(
                icon = McaIcons.Shield,
                title = stringResource(R.string.agent_approval_settings_card_title),
                tone = if (selected == AgentApprovalPresetUi.AUTONOMOUS) {
                    RuntimeTone.ERROR
                } else {
                    RuntimeTone.ACCENT
                }
            )
            Text(
                text = stringResource(R.string.agent_approval_settings_card_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AgentApprovalPresetUi.entries.forEach { preset ->
                // Resolved in composition: the semantics block below is not a composable scope.
                val title = stringResource(preset.titleRes)
                val tierDescription = stringResource(
                    R.string.agent_approval_settings_tier_content_description,
                    title
                )
                McaChip(
                    selected = preset == selected,
                    onClick = {
                        if (preset == AgentApprovalPresetUi.AUTONOMOUS && selected != preset) {
                            confirmFullAccess = true
                        } else {
                            onSelect(preset)
                        }
                    },
                    label = { Text(title) },
                    modifier = Modifier.semantics {
                        contentDescription = tierDescription
                    }
                )
            }
        }
        Text(
            text = stringResource(selected.descriptionRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (selected == AgentApprovalPresetUi.AUTONOMOUS) {
            Text(
                text = stringResource(R.string.agent_approval_settings_autonomous_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
