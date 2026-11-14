package com.muyuchat.feature.dsh.workspace.web

import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muyuchat.core.dsh.runtime.nativeslot.NativeSlotHostController

/**
 * Native half of the slot feature (M09): reads what the page published, draws it with real views, and sends the activation back.
 *
 * Thin on purpose. Every decision - what to show, when a list is stale, whether a callback is legal - lives in
 * [NativeSlotHostController] where it is unit-tested; this file only draws and moves strings across the WebView boundary.
 */
object DshNativeSlotBridge {

    /**
     * Reads `window.__MCA_NATIVE_SLOTS__` as JSON.
     *
     * `evaluateJavascript` returns the value as a JSON string, so an absent object arrives as the literal "null" and the controller
     * treats that as "nothing published yet" rather than as an error.
     */
    fun probe(webView: WebView?, onResult: (String?) -> Unit) {
        if (webView == null) {
            onResult(null)
            return
        }
        runCatching {
            webView.evaluateJavascript("JSON.stringify(window.__MCA_NATIVE_SLOTS__ || null)") { raw ->
                onResult(unquote(raw))
            }
        }.onFailure { onResult(null) }
    }

    /**
     * Delivers a validated callback to the page.
     *
     * The JSON is embedded directly rather than passed as a string so the page sees an object; it was already produced by the
     * contract, so it is known to be a single-line object of ids, an action and an optional bounded payload.
     */
    fun dispatch(webView: WebView?, callbackJson: String?) {
        if (webView == null || callbackJson.isNullOrBlank()) return
        runCatching {
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('mca-native-slot-callback'," +
                    "{detail:$callbackJson}))",
                null
            )
        }
    }

    /** `evaluateJavascript` wraps strings in quotes and escapes them; a JSON payload must be unwrapped before parsing. */
    internal fun unquote(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return null
        return runCatching {
            org.json.JSONTokener(text).nextValue() as? String
        }.getOrNull()
    }
}

/**
 * Draws the published slots as a row of real buttons.
 *
 * Renders nothing at all when there is nothing to show - a slot bar with an empty shell would be worse than no bar, and the controller
 * already reports why it is empty for diagnostics.
 */
@Composable
fun DshNativeSlotBar(
    webView: WebView?,
    modifier: Modifier = Modifier,
    refreshKey: Any? = null
) {
    val controller = remember { NativeSlotHostController() }
    var model by remember { mutableStateOf(controller.model()) }

    // Re-probe whenever the page signals it has finished loading something new.
    androidx.compose.runtime.LaunchedEffect(webView, refreshKey) {
        DshNativeSlotBridge.probe(webView) { raw ->
            model = controller.applyPublished(raw)
        }
    }

    if (model.items.isEmpty()) return

    Row(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        model.items.forEach { item ->
            TextButton(
                enabled = item.enabled,
                onClick = {
                    if (!controller.beginActivation(item.id)) return@TextButton
                    model = controller.model()
                    val callback = controller.callbackFor(item.id)
                    DshNativeSlotBridge.dispatch(webView, callback)
                    controller.endActivation(item.id)
                    model = controller.model()
                }
            ) {
                Text(item.title)
            }
        }
    }
}
