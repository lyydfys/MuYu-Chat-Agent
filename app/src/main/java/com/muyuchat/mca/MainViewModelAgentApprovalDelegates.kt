package com.muyuchat.mca

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.feature.settings.AgentApprovalPresetUi
import com.muyuchat.mca.agent.security.AgentToolApprovalPolicyStore

/**
 * Settings-page intent for the Agent approval tier.
 *
 * Kept as a delegate file because `MainViewModel.kt` is at its 1000-line ceiling. The write is
 * synchronous and immediately visible to the next tool decision: the store caches the encoded
 * document it just wrote, and the permission hook reads [AgentToolApprovalPolicyStore.current] on
 * every call, so no state broadcast is needed for the change to take effect.
 */
internal fun MainViewModel.setAgentApprovalPreset(preset: AgentApprovalPresetUi) {
    val store = AgentToolApprovalPolicyStore(getApplication())
    if (AgentApprovalPolicyPresets.selectedFor(store) == preset &&
        AgentApprovalPolicyPresets.isPreset(store.current())
    ) {
        // Already exactly this preset: skip the write so an accidental re-tap cannot rewrite a
        // document the user hand-edited into a preset shape in the meantime.
        return
    }
    AgentApprovalPolicyPresets.apply(store, preset)
    showStatus(getApplication<Application>().getString(preset.titleRes))
}

/** One persisted policy shared by the Agent and experiment settings pages. */
@Composable
internal fun MainViewModel.rememberAgentApprovalPreset(): AgentApprovalPresetUi {
    val store = remember(this) { AgentToolApprovalPolicyStore(getApplication()) }
    val updates = remember(store) { store.policies() }
    val initial = remember(store) { store.current() }
    return AgentApprovalPolicyPresets.presetFor(updates.collectAsStateWithLifecycle(initial).value)
}
