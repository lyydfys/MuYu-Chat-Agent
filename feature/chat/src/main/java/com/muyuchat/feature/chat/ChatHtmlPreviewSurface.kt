package com.muyuchat.feature.chat

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One short-lived view per explicit open. Never share chat browser history or a JS bridge. */
@Composable
internal fun ChatHtmlPreviewSurface(
    document: ChatHtmlDocument,
    modifier: Modifier,
    onUnavailable: () -> Unit
) {
    val page by produceState<String?>(null, document) {
        value = withContext(Dispatchers.Default) { chatPreviewPage(document) }
    }
    val encoded = page ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            active = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> PreviewContainer(context).apply { open(encoded, onUnavailable) } },
        update = { it.setActive(active) },
        onRelease = { it.release() }
    )
}

private class PreviewContainer(context: Context) : FrameLayout(context) {
    private var preview: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun open(page: String, onUnavailable: () -> Unit) {
        try {
            val view = WebView(context)
            preview = view
            view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            view.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                domStorageEnabled = false
                setGeolocationEnabled(false)
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
                javaScriptEnabled = true
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
            view.setDownloadListener { _, _, _, _, _ -> }
            view.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? {
                    // WebView can also pass loadData's own top-level data URL to this callback.
                    if (isInlineChatPreviewResource(request.url.toString(), request.isForMainFrame, page)) {
                        return null
                    }
                    return WebResourceResponse(
                        "text/plain", "UTF-8", 403, "Offline", emptyMap(), ByteArrayInputStream(ByteArray(0))
                    )
                }

                override fun onReceivedError(
                    view: WebView, request: WebResourceRequest, error: WebResourceError
                ) {
                    if (request.isForMainFrame && view === preview) onUnavailable()
                }

                override fun onReceivedHttpError(
                    view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse
                ) {
                    if (request.isForMainFrame && view === preview) onUnavailable()
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (view === preview) {
                        preview = null
                        removeView(view)
                        view.destroy()
                        onUnavailable()
                    }
                    return true
                }
            }
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            view.loadData(page, "text/html", "base64")
        } catch (_: RuntimeException) {
            release()
            post { onUnavailable() }
        }
    }

    fun setActive(active: Boolean) {
        if (active) preview?.onResume() else preview?.onPause()
    }

    fun release() {
        val view = preview ?: return
        preview = null
        removeView(view)
        view.stopLoading()
        view.webChromeClient = null
        view.destroy()
    }
}
