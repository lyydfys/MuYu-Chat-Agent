package com.muyuchat.mca

import com.muyuchat.mca.priv.PrivChannelState

/**
 * Pure decision rule for what happens when the user taps the Privileged Channel capability row.
 *
 * Previously `McaAgentSettingsScreen` tried `startActivity(getLaunchIntentForPackage(...))` inside
 * a silent `runCatching` whenever the external binder was absent. When no external app was
 * installed, `getLaunchIntentForPackage` returned `null` and the resulting NPE was swallowed,
 * producing zero visible feedback even though the built-in ADB channel was already available.
 */
internal enum class PrivChannelTapAction {
    REQUEST_EXTERNAL_PERMISSION,
    OPEN_SETUP_DIALOG
}

internal object PrivChannelActionResolver {

    fun resolveTapAction(
        embeddedState: PrivChannelState,
        externalBinderAlive: Boolean,
        externalAuthorized: Boolean
    ): PrivChannelTapAction {
        val embeddedReady = embeddedState is PrivChannelState.Ready
        return if (!embeddedReady && externalBinderAlive && !externalAuthorized) {
            PrivChannelTapAction.REQUEST_EXTERNAL_PERMISSION
        } else {
            PrivChannelTapAction.OPEN_SETUP_DIALOG
        }
    }
}
