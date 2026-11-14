package com.muyuchat.feature.dsh.workspace.web

import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muyuchat.core.dsh.runtime.nativeslot.NativeSlotHostController
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Native half of the slot feature (M09): reads what the page published, draws it with real views, and sends the activation back.
 *
 * Thin on purpose. Every decision - what to show, when a list is stale, whether a callback is legal - lives in
 * [NativeSlotHostController] where it is unit-tested; this file only draws and moves strings across the WebView boundary.
 */
object DshNativeSlotBridge {

    /** How often, and how many times, to look for a publication that arrives after the page renders. */
    private const val PROBE_ATTEMPTS = 240
    private const val PROBE_INTERVAL_MS = 750L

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

    /** Suspending form of [probe], so a caller can look repeatedly without nesting callbacks. */
    suspend fun probeNow(webView: WebView?): String? = suspendCancellableCoroutine { continuation ->
        probe(webView) { raw -> if (continuation.isActive) continuation.resume(raw) }
    }

    /**
     * Probes until something is published or the attempts run out.
     *
     * The web half publishes while the page is still settling, which is reliably AFTER the composable is first attached. A single
     * probe therefore sees nothing and, without this loop, would never look again - that race is why the bar stayed empty even with a
     * correct declaration.
     */
    suspend fun probeUntilPublished(webView: WebView?, onPublished: (String) -> Unit) {
        repeat(PROBE_ATTEMPTS) {
            val raw = probeNow(webView)
            if (!raw.isNullOrBlank()) {
                onPublished(raw)
                return
            }
            delay(PROBE_INTERVAL_MS)
        }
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
        val unwrapped = runCatching {
            org.json.JSONTokener(text).nextValue() as? String
        }.getOrNull()
        // evaluateJavascript encodes a JS null result as the four characters "null" including quotes, which unwraps to the STRING
        // "null" rather than to nothing. Handing that to the parser produced a SHAPE rejection on every probe - the payload was
        // simply not there yet, not malformed.
        if (unwrapped == null || unwrapped.isBlank() || unwrapped == "null") return null
        return unwrapped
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

    // One diagnostic line, deliberately: two rounds were spent guessing whether this composable was even reached, and a screenshot
    // cannot answer that. "composed" proves the call site; "published" proves the probe; "empty" proves the window ran out.
    android.util.Log.i(
        "McaNativeSlot",
        "bar composed webView=" + (webView != null) + " refreshKey=" + (refreshKey != null)
    )

    LaunchedEffect(webView, refreshKey) {
        DshNativeSlotBridge.probeUntilPublished(webView) { raw ->
            model = controller.applyPublished(raw)
            android.util.Log.i("McaNativeSlot", "published items=" + model.items.size + " reason=" + model.reason)
        }
        android.util.Log.i("McaNativeSlot", "probe finished items=" + model.items.size)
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
