package com.muyuchat.mca

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.feature.chat.SwipeBackPage

/**
 * One top-level tab overlay with the shared tab crossfade.
 *
 * Layout/visibility contract: the overlay still fills the same Box slot it always did and still
 * hosts the same [SwipeBackPage] + screen call; only the appearance transition changed from "outgoing
 * page disappears, incoming page slides in" to a [Crossfade] driven by [McaMotion.fade]. The chat page
 * is intentionally **not** wrapped: it is the always-composed base layer below these overlays, so its
 * `ChatViewModel`, draft, scroll and focus state never leave composition on a tab switch.
 *
 * `SaveableStateHolder` keeps each overlay tab's `rememberSaveable` state across the disposal that
 * ends the fade. Keeping hidden tabs permanently composed would preserve plain `remember` too, but
 * would run their background effects and polling on every other tab -- not acceptable here.
 */
@Composable
internal fun CrossfadeTabPage(
    visible: Boolean,
    stateHolder: SaveableStateHolder,
    tabKey: String,
    label: String,
    onDismissStart: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable (Modifier, () -> Unit) -> Unit,
) {
    Crossfade(
        targetState = visible,
        animationSpec = McaMotion.fade(TAB_SWITCH_FADE_MILLIS),
        modifier = Modifier.fillMaxSize(),
        label = label,
    ) { shown ->
        if (shown) {
            stateHolder.SaveableStateProvider(tabKey) {
                // A completed slide is already offscreen. Dispose its motion owner even
                // while Crossfade retains the slot. External tab switches keep their fade.
                val dismissed = remember { mutableStateOf(false) }
                SwipeBackPage(
                    visible = visible || !dismissed.value,
                    onDismissStart = onDismissStart,
                    onDismiss = {
                        if (visible) {
                            dismissed.value = true
                            onDismiss()
                        }
                    },
                    content = content,
                )
            }
        }
    }
}
