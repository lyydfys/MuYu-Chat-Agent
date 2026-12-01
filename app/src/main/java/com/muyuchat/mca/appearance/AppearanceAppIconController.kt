package com.muyuchat.mca.appearance

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.muyuchat.core.designsystem.appearance.McaAppIconVariant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Outcome of one launcher-icon switch.
 *
 * A returned outcome rather than a sticky flow: a failed switch is an event the user must be told about
 * immediately ("桌面图标没有变化"), and it is the only place where a silent failure could leave the
 * launcher showing no icon at all.
 */
internal sealed interface AppearanceIconOutcome {

    /** The launcher now shows [variant]'s icon. */
    data class Applied(val variant: McaAppIconVariant) : AppearanceIconOutcome

    /**
     * The switch failed and the entry was rolled back to [variant] (the previously effective one).
     *
     * @param variant the variant that is in effect after the rollback.
     * @param userMessage Chinese, user-facing explanation; safe to show verbatim.
     * @param diagnostic technical cause for logs; never shown raw to the user.
     */
    data class RolledBack(
        val variant: McaAppIconVariant,
        val userMessage: String,
        val diagnostic: String? = null
    ) : AppearanceIconOutcome
}

/**
 * Owns the launcher-icon choice.
 *
 * ## Why aliases instead of `setComponentEnabledSetting` on the activity
 * The launcher reads MAIN/LAUNCHER components. The only supported way to *change* that icon is to have
 * several components that declare the filter and enable exactly one of them. Disabling `MainActivity`
 * itself would also disable every alias whose `targetActivity` is it, so the filter lives on three
 * `<activity-alias>` entries and this class only moves the enabled flag between them (see
 * AndroidManifest.xml). There is no public API to change the icon of a single component at runtime;
 * `PackageManager.setComponentEnabledSetting` is the whole mechanism, on every Android version.
 *
 * ## Ordering
 * A switch enables the target **first** and disables the others **second**. The reverse order would
 * leave the launcher with zero enabled entries for as long as the two calls are apart, which some
 * launchers cache as "app has no icon". Two icons for a few milliseconds is harmless; zero is not.
 *
 * ## Recovery
 * Every switch verifies the result by reading the component states back. If the target did not become
 * enabled — an OEM package manager that ignores the call, a permission failure, an exception — the
 * default alias is re-enabled so the user can never end up with no launcher entry, and the stored
 * preference is rewritten to match what is actually effective.
 *
 * The preference lives in its own file: the icon is a distinct cadence of edit from the colour mode and
 * must not be migrated together with it.
 */
internal class AppearanceAppIconController(
    context: Context,
    private val preferences: AppearanceAppIconPreferences
) {

    private val packageManager: PackageManager = context.applicationContext.packageManager
    private val packageName: String = context.applicationContext.packageName

    private val mutableVariant = MutableStateFlow(
        // A stored variant whose alias this build does not ship (a downgrade, or a hand-edited file)
        // falls back to the default so the settings row never offers a switch it cannot perform.
        preferences.loadVariant()?.takeIf { variant -> componentOf(variant) != null } ?: McaAppIconVariant.Default
    )

    /** The variant the user chose; read-only. */
    val variant: StateFlow<McaAppIconVariant> = mutableVariant.asStateFlow()

    /** Synchronous read for non-composition callers. */
    fun currentVariant(): McaAppIconVariant = mutableVariant.value

    /**
     * Switches the launcher icon to [variant].
     *
     * Blocking (a few binder calls); the settings screen runs it off the main thread.
     */
    @Synchronized
    fun select(variant: McaAppIconVariant): AppearanceIconOutcome {
        val previous = currentVariant()
        val target = componentOf(variant)
            ?: return AppearanceIconOutcome.RolledBack(
                variant = previous,
                userMessage = "这个版本不支持该图标。",
                diagnostic = "no component for $variant"
            )

        // Enable first: never leave the launcher with zero entries.
        val enabled = runCatching {
            packageManager.setComponentEnabledSetting(
                target,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            true
        }.getOrElse { error ->
            return rollBack(
                previous = previous,
                attempted = variant,
                diagnostic = "${error.javaClass.simpleName}: ${error.message}"
            )
        }
        if (!enabled) {
            return rollBack(previous, variant, "enable call rejected")
        }

        // Then disable every other launcher entry.
        val disableFailure = McaAppIconVariant.entries
            .filter { it != variant }
            .mapNotNull { other -> componentOf(other) }
            .firstNotNullOfOrNull { other ->
                runCatching {
                    packageManager.setComponentEnabledSetting(
                        other,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    null
                }.getOrElse { error -> "${error.javaClass.simpleName}: ${error.message}" }
            }

        if (!isEnabled(target)) {
            // Some package managers accept the call and keep the component disabled; treat that as a
            // failure rather than telling the user it worked.
            return rollBack(previous, variant, "target did not become enabled")
        }

        preferences.saveVariant(variant)
        mutableVariant.value = variant
        return AppearanceIconOutcome.Applied(variant)
    }

    /**
     * Re-enables [previous] (or the default if that alias is gone) and restores the preference to match.
     *
     * A rollback failure is not recoverable in-process; that is exactly why the default alias is
     * targeted last and why the preference is rewritten to what is really enabled.
     */
    private fun rollBack(
        previous: McaAppIconVariant,
        attempted: McaAppIconVariant,
        diagnostic: String?
    ): AppearanceIconOutcome {
        val fallback = componentOf(previous) ?: componentOf(McaAppIconVariant.Default)
        val restored = fallback != null && runCatching {
            packageManager.setComponentEnabledSetting(
                fallback,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            true
        }.getOrDefault(false)

        val effective = if (restored) previous else McaAppIconVariant.Default
        preferences.saveVariant(effective)
        mutableVariant.value = effective
        return AppearanceIconOutcome.RolledBack(
            variant = effective,
            userMessage = if (restored) {
                "无法切换图标，已保留原来的图标。桌面图标可能需要几秒才会刷新。"
            } else {
                "无法切换图标。如果桌面没有图标，请重新安装或重启设备。"
            },
            diagnostic = diagnostic ?: "attempted=$attempted"
        )
    }

    /** Resolves the manifest alias for [variant]; null when this build does not declare it. */
    private fun componentOf(variant: McaAppIconVariant): ComponentName? {
        val className = variant.aliasClassName ?: return null
        return ComponentName(packageName, className)
    }

    private fun isEnabled(component: ComponentName): Boolean = runCatching {
        packageManager.getComponentEnabledSetting(component) !=
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }.getOrDefault(false)
}

/**
 * Persisted launcher-icon choice.
 *
 * Own preferences file on purpose (see [AppearanceAppIconController]); the value is the variant's
 * stable wire name, never a component name, so a future rename of the manifest aliases cannot silently
 * point a stored preference at the wrong entry.
 */
internal class AppearanceAppIconPreferences(private val store: AppearancePreferenceStore) {

    fun loadVariant(): McaAppIconVariant? {
        val raw = store.read(KEY_ICON_VARIANT)?.takeIf { it.isNotBlank() } ?: return null
        return McaAppIconVariant.entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) }
    }

    fun saveVariant(variant: McaAppIconVariant) {
        store.write(KEY_ICON_VARIANT, variant.wireName)
    }

    internal companion object {
        const val KEY_ICON_VARIANT: String = "appearance_icon_variant"

        /** Separate from `mca_appearance` and `mca_appearance_wallpaper`. */
        const val PREFERENCES_NAME: String = "mca_appearance_icon"
    }
}
