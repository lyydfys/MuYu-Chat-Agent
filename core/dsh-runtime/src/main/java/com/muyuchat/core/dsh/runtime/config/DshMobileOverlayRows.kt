package com.muyuchat.core.dsh.runtime.config

/**
 * App-side settings projected into the mobile seam plugin's YAML `config:` block.
 *
 * Why a typed projection instead of a free-form map: the row is regenerated on every host
 * generation from App state, and a `Map<String, Any>` would let a caller emit a key the plugin does
 * not read (an untyped injection in file form, MCA_PROJECT_HARD_LOCK section 7). The plugin receives this
 * object as `config` and republishes exactly these keys as `window.__mcaMobile`, which is the one
 * channel the inlined asset reads.
 *
 * Defaults mirror the shipped asset contract: keyboard/iterator/xterm on, Enter remap off until a
 * real-device pass proves it does not break an IME, and no font-size override (`null` = inherit).
 */
data class DshMobileFlags(
    val keyboard: Boolean = true,
    val iterator: Boolean = true,
    val xterm: Boolean = true,
    val enterRemap: Boolean = false,
    val fontSizePx: Int? = null
)

/**
 * The `- insert:` rows that add MCA's mobile adaptation to the official DSH Web UI.
 *
 * Why an overlay row and not a payload edit: the verified payload tree is hash-checked and replaced
 * on every upgrade, so a package written inside it would be lost and would break verification. The
 * official loader already applies patch rows from the seeded home `cordis.patch.yml`, so MCA
 * contributes one declarative row instead of touching official bytes.
 *
 * Why a bare package specifier: measured on device (2026-10-25, see `DshTerminalSeamInstaller`), a
 * `./`-relative row is resolved against `DSH_HOME`, never against the profile, so only a package
 * name resolved through `profiles/web/node_modules` is actually imported. The installer writes the
 * package there; this file only emits the rows, which keeps it Android-free and unit testable.
 *
 * Row ids are stable: `mca-mobile` is the single row, and the plugin cannot be inserted twice because
 * the installer owns exactly that one insert block.
 */
object DshMobileOverlayRows {

    /** Stable id of the one row MCA owns inside its own insert block. */
    const val ROW_ID = "mca-mobile"

    /** The package specifier the loader resolves from `profiles/web/node_modules`. */
    const val MODULE_SPECIFIER = "@mca/dsh-mobile"

    /**
     * Row ids this owner is responsible for, so the overlay merge can answer "is this ours?"
     * without duplicating the id list in the composition policy.
     */
    val MANAGED_ROW_IDS: Set<String> = setOf(ROW_ID)

    /** True when [id] (a block id or an insert row id) belongs to the mobile seam. */
    fun isMobileRow(id: String): Boolean = id in MANAGED_ROW_IDS

    /** The `name:` value of the row; one constant so the installer and rows cannot drift apart. */
    fun moduleSpecifier(): String = MODULE_SPECIFIER

    /**
     * Renders the owned insert block for one host generation.
     *
     * The block carries its own ownership comment because the seeder's three-way merge preserves
     * any insert block it has no managed marker for: that comment is what tells a reader (and a
     * later generation) that this single-row block is MCA's and not a hand-written user patch.
     * `appVersion` and `locale` are prose-free identifiers used for diagnostics inside the page;
     * they still pass through [yamlScalar] because a user-visible string must never be able to add
     * YAML structure. An absent font size writes no line at all, so "inherit" stays the absence of
     * a key rather than a fabricated 0.
     */
    fun block(appVersion: String, locale: String, flags: DshMobileFlags): String = buildString {
        appendLine("- insert:")
        appendLine("    # MCA-owned mobile adaptation row ($ROW_ID). Regenerated per host generation;")
        appendLine("    # every other row in this file belongs to the seeder or to the user.")
        appendLine("    - id: $ROW_ID")
        appendLine("      name: '$MODULE_SPECIFIER'")
        appendLine("      config:")
        appendLine("        appVersion: ${yamlScalar(appVersion)}")
        appendLine("        locale: ${yamlScalar(locale)}")
        appendLine("        keyboard: ${flags.keyboard}")
        appendLine("        iterator: ${flags.iterator}")
        appendLine("        xterm: ${flags.xterm}")
        appendLine("        enterRemap: ${flags.enterRemap}")
        flags.fontSizePx?.takeIf { it > 0 }?.let { appendLine("        fontSizePx: $it") }
    }

    /**
     * Single-quoted YAML scalar limited to printable ASCII.
     *
     * Why so narrow: the patch file is consumed by the official loader, so one stray newline or tab
     * would either change the document structure or fail a strict reader, and a non-ASCII glyph
     * would make the file depend on an encoding the host does not promise. Interior single quotes
     * are doubled, which is the only escape a single-quoted YAML scalar defines.
     */
    fun yamlScalar(value: String): String = buildString(value.length + 2) {
        append('\'')
        for (char in value) {
            when {
                char == '\'' -> append("''")
                char.code in 0x20..0x7E -> append(char)
                char.code in 0x80..0x10FFFF -> append('?')
            }
        }
        append('\'')
    }
}
