package com.muyuchat.core.dsh.a11y.android

/**
 * App-internal gate onto the accessibility typing path.
 *
 * The a11y tools reach the controller over the capability bridge, but the share entry lives inside this app and needs the same capability
 * synchronously: the composer is a contenteditable editor that ignores synthetic DOM events, so the only path that actually writes into it is the
 * accessibility one, and it only exists while the service is bound.
 *
 * Deliberately small: it holds the live service, forwards one call, and reports failure instead of pretending. Nothing here widens what the
 * accessibility service can do - it is the same ACTION_SET_TEXT + paste fallback the tools use.
 */
object DshA11yTextGate {

    @Volatile
    private var service: DshA11yService? = null


    internal fun bind(bound: DshA11yService) {
        service = bound
    }

    internal fun unbind() {
        service = null
    }

    /** True while the user has the accessibility service enabled and bound. */
    fun isAvailable(): Boolean = service != null

    /**
     * Types [text] into whatever the system currently reports as the focused input field.
     *
     * Returns false when the service is not bound or the field refuses it, so a caller can keep the pending text rather than losing it.
     */
    fun type(text: String): Boolean {
        val bound = service ?: return false
        return runCatching { DshA11yService.controller.typeIntoFocused(bound, text) }.getOrDefault(false)
    }
}
