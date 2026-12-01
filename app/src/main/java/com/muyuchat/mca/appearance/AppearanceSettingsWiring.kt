package com.muyuchat.mca.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.core.designsystem.appearance.McaAppIconVariant
import com.muyuchat.feature.settings.SettingsAppearanceIconUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The appearance row the settings page can actually change: the launcher-icon variant.
 *
 * This lives in `:app` and not in `feature:settings` because the settings module has no package manager
 * and must not enable or disable components itself. Keeping the implementation here makes it easy to
 * confirm that every row the page draws has a real writer behind it; the failure this file exists to
 * prevent is a page whose rows all render and do nothing.
 *
 * There is deliberately no background-image row. Two earlier attempts shipped one and both were removed
 * after device testing: the appearance store had no renderer, and the app-wide backdrop it was later
 * pointed at is covered by surfaces that paint their own opaque background, so picking an image changed
 * nothing visible. A background image already exists as 菜单 › 聊天背景, which owns scopes, alpha, blur
 * and scale and draws inside the conversation canvas.
 */
internal class AppearanceSettingsWiring(
    val icon: SettingsAppearanceIconUiState,
    val onSelectIcon: (McaAppIconVariant) -> Unit
)

/**
 * Builds the wiring once per composition.
 *
 * `AppearanceAppIconController.select` performs binder calls plus a rollback path, so it always runs off
 * the main thread; the row is marked busy before that hop so a fast second tap cannot race the first.
 */
@Composable
internal fun rememberAppearanceSettingsWiring(): AppearanceSettingsWiring {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // applicationContext: the owner outlives a rotation, and the activity must not be retained.
    val appContext = context.applicationContext

    val iconController = remember(appContext) {
        AppearanceAppIconController(
            appContext,
            AppearanceAppIconPreferences(
                SharedPreferencesAppearanceStore(
                    appContext,
                    AppearanceAppIconPreferences.PREFERENCES_NAME
                )
            )
        )
    }

    var iconState by remember {
        mutableStateOf(SettingsAppearanceIconUiState(selected = iconController.currentVariant()))
    }

    return AppearanceSettingsWiring(
        icon = iconState,
        onSelectIcon = { variant ->
            scope.launch {
                iconState = iconState.copy(busy = true, message = null)
                val outcome = withContext(Dispatchers.IO) { iconController.select(variant) }
                iconState = when (outcome) {
                    is AppearanceIconOutcome.Applied ->
                        SettingsAppearanceIconUiState(selected = outcome.variant)

                    is AppearanceIconOutcome.RolledBack ->
                        SettingsAppearanceIconUiState(
                            selected = outcome.variant,
                            message = outcome.userMessage
                        )
                }
            }
        }
    )
}
