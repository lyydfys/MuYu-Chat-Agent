package com.muyuchat.core.designsystem.appearance

/**
 * The launcher-icon variants this app can show.
 *
 * Lives in the design system because the appearance panel renders it and the panel is a
 * design-system-facing surface; [aliasClassName] is the manifest `<activity-alias>` the app's
 * `AppearanceAppIconController` toggles. The design system never touches `PackageManager` — it only
 * carries the names, so `:feature:settings` can draw the picker without a dependency on `:app`.
 *
 * Three variants, not N: every variant is one more enabled/disabled component the launcher has to
 * re-read, and each needs its own adaptive-icon resource. Two alternatives cover "brand colour" and
 * "dark plate" without turning the manifest into a matrix.
 */
public enum class McaAppIconVariant(
    /** User-visible label. */
    public val label: String,
    /** Stable identifier; never localised, safe to persist. */
    public val wireName: String,
    /** Manifest alias component, or null when this variant needs no alias (the default entry). */
    public val aliasClassName: String?
) {
    DEFAULT("默认图标", "default", "com.muyuchat.mca.MainActivityIconDefault"),
    ALT1("蓝色图标", "alt1", "com.muyuchat.mca.MainActivityIconAlt1"),
    ALT2("深色图标", "alt2", "com.muyuchat.mca.MainActivityIconAlt2");

    public companion object {
        /** A fresh install ships the default icon. */
        public val Default: McaAppIconVariant = DEFAULT

        /** Resolves a stored wire name; unknown text falls back to [Default]. */
        public fun fromWire(raw: String?): McaAppIconVariant {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return Default
            return entries.firstOrNull { it.wireName.equals(text, ignoreCase = true) } ?: Default
        }
    }
}
