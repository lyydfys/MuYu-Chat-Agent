package com.muyuchat.core.dsh.runtime.startup

/**
 * Compatibility aliases for the startup timeline types.
 *
 * The canonical declarations moved to [com.muyuchat.core.dsh.contract.startup] so the workspace
 * feature can read them through `:core:dsh-contract` without depending on this runtime module.
 * The runtime recorder and existing runtime imports/tests keep resolving the same simple names;
 * new code should import the contract package directly. The aliases are pure name bindings, not a
 * second model: there is exactly one enum/event/progress declaration.
 */
typealias DshStartupStage = com.muyuchat.core.dsh.contract.startup.DshStartupStage

typealias DshStartupEvent = com.muyuchat.core.dsh.contract.startup.DshStartupEvent

typealias DshStartupProgress = com.muyuchat.core.dsh.contract.startup.DshStartupProgress
