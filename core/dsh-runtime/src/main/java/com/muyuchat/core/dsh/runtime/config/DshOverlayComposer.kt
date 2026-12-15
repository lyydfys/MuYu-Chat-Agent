package com.muyuchat.core.dsh.runtime.config

import com.muyuchat.core.dsh.runtime.process.DshClientComposerInstaller
import com.muyuchat.core.dsh.runtime.process.DshClientSlotInstaller

/**
 * One model row as the overlay writer sees it. The seeder's catalog adapter owns discovery and
 * failures; this type is only the immutable row needed to render `llm-pi-ai`.
 */
internal data class DshOverlayModel(
    val id: String,
    val displayName: String,
    val contextWindow: Int?,
    val maxOutputTokens: Int? = null
)

/**
 * Renders the MCA-owned `cordis.patch.yml` body for one host generation.
 *
 * This is deliberately separate from [DshGatewayConfigSeeder]: seeding owns home classification,
 * template/marker migration, merge and atomic publication; this composer owns the exact declarative
 * rows and the kernel/advisory shell split. It has no file or process side effects, so both modes
 * can be tested without a device and the seeder no longer grows every time a platform row changes.
 *
 * The MCA provider row exists only for a generation with a concrete gateway endpoint. An
 * account-only generation writes no `llm-pi-ai` row: a placeholder baseURL/token for a gateway that
 * does not exist would be a dishonest composed configuration.
 *
 * Version contract (verified against the official 0.2.2-rc.5 and 0.3.0-rc.2 closures): every row id
 * this composer targets still exists in 0.3.0-rc.2 with the same config schema. `bash-sandbox`,
 * `pwsh-sandbox`, `session-telemetry-otel`, `permission`, `compaction-basic` and `insert` live in
 * `dsh-base`; `session-log-download` (`@deepseek-ai/dsh-session-log-export`),
 * `workspace-controller` and `compaction-basic`'s web override live in `dsh-web-app`. 0.3.0-rc.2
 * moved the model-facing tool rows into agent presets, but host-plane registrations
 * (`tools`/`ctx.tools.register`, `ctx.shell`, `ctx.shellEnv`) are inherited by preset scopes, so
 * the MCA inserts below keep reaching every preset agent. New 0.3.0-rc.2 desktop-only rows
 * (`desktop-product-telemetry`, `product-analytics`, `ui-cua`, `ui-sidebar-browser`,
 * `workspace-dependencies`) are already disabled by the official bundle's platform/profileContext
 * expressions for a non-desktop Web profile, so they need no MCA row and are not added to
 * [DshManagedOverlay.MANAGED_ROW_IDS].
 */
internal object DshOverlayComposer {

    /** 15 minutes: above a phone local-model prefill, below an indefinitely stuck backend. */
    private const val STREAM_IDLE_TIMEOUT_MILLIS = 900_000

/**
 * Tokens the official compaction service keeps free above the completion budget, overriding its 65536 default.
 *
 * The default assumes a window much larger than the completion budget. An MCA model advertising 128000 context with a 64000
 * completion budget leaves 64000 for messages, so the default reserve drives the pressure budget negative and the host refuses
 * to switch to that model at all (MODEL_SWITCH_COMPACTION_FAILED, measured on device in a fresh session). The completion budget
 * already covers the next request, so this reserve only absorbs growth.
 */
private const val COMPACTION_HEADROOM_TOKENS = 8192

    fun compose(
        config: DshRuntimeConfig,
        baseUrl: String?,
        models: List<DshOverlayModel>,
        sandbox: DshSandboxEnforcement
    ): String = buildString {
        appendLine("# MCA-owned DSH overlay. Regenerated for each Android DSH host generation.")
        appendLine("# Source of truth: core/dsh-runtime DshOverlayComposer. Do not copy the")
        appendLine("# reference Android app's danger-full-access / approval:never configuration.")
        // The official shell executor is either kept (with MCA's Landlock runner as its enforcement
        // backend) or replaced by the advisory bash-local executor. The marker line makes the
        // chosen fact machine-checkable by the honesty gate and readable by diagnostics: a
        // workspace-write preset without a kernel runner is advisory, never isolation.
        // 0.3.0-rc.2 keeps the same two rows (`sandbox` still accepts runnerCommand /
        // runnerFailureSignatures / probeTimeoutMs, and `bash-sandbox` still accepts timeoutMs).
        when (sandbox) {
            is DshSandboxEnforcement.Kernel -> {
                appendLine("# mca-sandbox: kernel (landlock abi=${sandbox.landlockAbi})")
                appendLine("- id: bash-sandbox")
                appendLine("  config:")
                appendLine("    timeoutMs: 60000")
                appendLine("- id: sandbox")
                appendLine("  config:")
                appendLine("    runnerCommand:")
                appendLine("      - ${yamlScalar(requireNotNull(config.sandboxRunnerFile).absolutePath)}")
                appendLine("    runnerFailureSignatures:")
                appendLine("      - \"mca-dsh-sandbox: \"")
                appendLine("    probeTimeoutMs: 3000")
            }

            is DshSandboxEnforcement.Advisory -> {
                appendLine("# mca-sandbox: advisory (${sandbox.reason.name})")
                appendLine("- id: bash-sandbox")
                appendLine("  disabled: true")
            }
        }
        appendLine("- id: pwsh-sandbox")
        appendLine("  disabled: true")
        appendLine("- id: session-log-download")
        appendLine("  disabled: true")
        appendLine("- id: session-telemetry-otel")
        appendLine("  disabled: true")
        appendLine("- id: permission")
        appendLine("  config:")
        appendLine("    presets:")
        appendLine("      read-only:")
        appendLine("        sandbox: read-only")
        appendLine("        approval: ask")
        appendLine("      workspace-write:")
        appendLine("        sandbox: workspace-write")
        appendLine("        approval: ask")
        appendLine("      danger-full-access:")
        appendLine("        sandbox: danger-full-access")
        appendLine("        approval: ask")
        appendLine("    defaultPreset: workspace-write")
        // The official workspace controller resolves its first-use directory from
        // documentsDirectory; Android has no OS Documents lookup, so it throws and the UI shows
        // "无法创建默认工作区". Pin the MCA-owned workspace so first use creates
        // <workspace>/deepseek-harness/default-workspace without a native directory picker.
        appendLine("- id: workspace-controller")
        appendLine("  config:")
        appendLine("    documentsDirectory: ${yamlScalar(config.workspaceDir.absolutePath)}")
        // The official compaction reserve defaults to 65536 tokens. An MCA model that advertises a 128k window with a 64k
        // completion budget then has no pressure budget left (128000 - 64000 - 65536 < 0), and the host refuses to switch to
        // it with MODEL_SWITCH_COMPACTION_FAILED - measured on device, in a brand new session, before any turn ran. The
        // adapter's own completion budget already covers the next request, so the reserve only has to absorb growth: 8192
        // keeps every advertised model usable instead of silently requiring one with a smaller completion budget.
        appendLine("- id: compaction-basic")
        appendLine("  config:")
        appendLine("    headroomTokens: $COMPACTION_HEADROOM_TOKENS")
        if (baseUrl != null) {
            appendLine("- id: llm-pi-ai")
            appendLine("  config:")
            appendLine("    providers:")
            appendLine("      mca:")
            appendLine("        displayName: MCA")
            appendLine("        api: openai-completions")
            appendLine("        baseURL: ${yamlScalar(baseUrl)}")
            appendLine("        apiKeyEnv: MCA_DSH_GATEWAY_TOKEN")
            // A local model's prefill can exceed the official 300 s stream idle window by minutes
            // (~10k-token tool catalogs at phone prefill rates). The official provider exposes this
            // bound per profile, so MCA raises it instead of injecting synthetic output to defeat
            // the watchdog. The elapsed-time guard for a genuinely stuck backend still applies.
            appendLine("        streamIdleTimeoutMs: $STREAM_IDLE_TIMEOUT_MILLIS")
            // An explicit empty sequence is required: a bare models: would be YAML null and would
            // fail the official provider configuration schema instead of opening the UI.
            appendLine(if (models.isEmpty()) "        models: []" else "        models:")
            for (model in models) {
                appendLine("          - id: ${yamlScalar(model.id)}")
                appendLine("            name: ${yamlScalar(model.displayName)}")
                val window = model.contextWindow?.takeIf { it > 0 }
                if (window != null) {
                    appendLine("            contextWindow: $window")
                } else {
                    // ECO-5: no window was advertised for this row, so no `contextWindow` may be
                    // written (a fabricated one would lie). Keep the official row shape and mark
                    // the gap in the file the maintenance/diagnostics path can read.
                    appendLine(
                        "            # mca: contextWindow unavailable; " +
                            "official compaction will refuse this model"
                    )
                }
                model.maxOutputTokens?.takeIf { it > 0 }?.let { budget ->
                    appendLine("            maxTokens: $budget")
                }
            }
        }
        // The insert block is MCA-owned whichever shell provider is composed; the marker keeps
        // that ownership stable when the advisory path's bash-local row is absent.
        appendLine("- insert:")
        appendLine("    # mca:managed-insert")
        // Advisory mode: the official executor is unconfined on this kernel, so bash-local is the
        // only honest provider. Kernel mode keeps the official bash-sandbox provider and does not
        // insert a second ctx.shell.
        if (sandbox is DshSandboxEnforcement.Advisory) {
            appendLine("    - id: bash-local")
            appendLine("      name: '@deepseek-ai/dsh-bash-local'")
            appendLine("      config:")
            appendLine("        cwd: ${yamlScalar(config.workspaceDir.absolutePath)}")
            appendLine("        timeoutMs: 60000")
        }
        // MCA's own tool packages. The five @deepseek-ai/dsh-tool-* reference packages were retired
        // and do not exist in the 0.3.0-rc.2 closure, so the working row names are @mca/dsh-tool-*.
        // They ship INSIDE the payload (dshroot/lib/node_modules/@mca/dsh-tool-*), verified
        // against their pins at assembly time, because a bare specifier resolves relative to the payload's node_modules -
        // and the isolated trial runs the candidate payload directly.
        // These are host-plane registrations (`ctx.tools.register` on the `tools` service); a preset
        // agent's scope inherits them (see the version contract above). Each package self-gates its
        // roster on APP_NOTIFY_PORT / APP_A11Y_PORT / APP_LOCAL_TOKEN and the external
        // privileged-service flags.
        appendLine("    - id: mca-tool-shizuku")
        appendLine("      name: '@mca/dsh-tool-shizuku'")
        appendLine("    - id: mca-tool-a11y")
        appendLine("      name: '@mca/dsh-tool-a11y'")
        // M08: high-impact device operations (settings/payment surfaces, destructive text) are confirmed through the official
        // approval UI. The earlier attempt at this row was blamed for unmounting the package, but the real cause was an
        // unguarded `ctx.approval` read inside apply() that threw; with that guarded the row is safe to set.
        appendLine("      config:")
        appendLine("        requireApprovalForHighImpact: true")
        appendLine("    - id: mca-tool-android")
        appendLine("      name: '@mca/dsh-tool-android'")
        appendLine("    - id: mca-tool-vscreen")
        appendLine("      name: '@mca/dsh-tool-vscreen'")
        appendLine("    - id: mca-tool-browser")
        appendLine("      name: '@mca/dsh-tool-browser'")
        // The official bash tool rebuilds its env from shellEnv contributors and drops ambient
        // DSH_* values; the bundled `bash` dispatcher needs DSH_PAYLOAD_DIR. The registry accepts
        // only DSH_* keys and aborts the whole registration on any other name, so TMPDIR is not
        // declared here (it survives through the executor's scrubbedParentEnv). The installer
        // writes this as a real package under profiles/web/node_modules because the loader
        // silently skips a row whose name is a relative .mjs file (device evidence 2026-10-25).
        appendLine("    - id: mca-shell-env")
        appendLine("      name: '@mca/dsh-shell-env'")
        appendLine("      config:")
        appendLine("        payloadDir: ${yamlScalar(config.payloadDir.absolutePath)}")
        // The browser-side slot bundle. Its `dsh.client` declaration makes the host publish a boot row for it, so
        // the page loads `lib/client.js` and the bundle registers into official slots through `ctx.slots.inject`.
        //
        // It is inert until something publishes a contribution table: with no `window.__MCA_SLOT__` the bundle
        // registers nothing and logs one warning. So this row changes no visible behaviour on its own, which is the
        // "off means the official page" property the A-line requires.
        //
        // The package must be a real directory under profiles/web/node_modules (the loader silently skips a row
        // whose name is a relative .mjs file - device evidence 2026-10-25), which is why
        // DshClientSlotInstaller writes it there rather than pointing at an asset path.
        appendLine("    - id: ${DshClientSlotInstaller.BLOCK_ID}")
        appendLine("      name: '${DshClientSlotInstaller.MODULE_SPECIFIER}'")
        //
        // No row is emitted for @mca/dsh-client-composer.
        //
        // It used to mount a three-button control (queue / steer / interrupt) beside the official submit controls. The official UI
        // already carries this as the `ui-conversation.busyEnter` setting, which this app composes, so the row was a second visible
        // control for the same choice - and the directive is to stay on the official UI. The package and its assets remain on disk but
        // nothing names them, and the loader only mounts what a row names.
    }
}
