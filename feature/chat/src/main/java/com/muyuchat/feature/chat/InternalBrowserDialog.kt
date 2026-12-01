package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaIconButton

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.feature.chat.R

private const val DEFAULT_SEARCH_URL_TEMPLATE = "https://www.google.com/search?q={query}"

@Composable
fun InternalBrowserDialog(
    initialUrl: String,
    onDismiss: () -> Unit,
    searchUrlTemplate: String = DEFAULT_SEARCH_URL_TEMPLATE
) {
    var task by remember(initialUrl) {
        mutableStateOf(BrowserTaskStateMachine.create("settings:web-preview", initialUrl))
    }
    InternalBrowserDialog(
        task = task,
        onTaskEvent = { task = BrowserTaskStateMachine.reduce(task, it) },
        onDismiss = onDismiss,
        searchUrlTemplate = searchUrlTemplate
    )
}

@Composable
fun InternalBrowserDialog(
    task: BrowserTask,
    onTaskEvent: (BrowserTaskEvent) -> Unit,
    onDismiss: () -> Unit,
    searchUrlTemplate: String = DEFAULT_SEARCH_URL_TEMPLATE
) {
    Dialog(
        onDismissRequest = {
            onTaskEvent(BrowserTaskEvent(task.taskId, task.navigationId, BrowserTaskAction.CANCEL))
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 14.dp),
            color = MaterialTheme.colorScheme.background,
            shape = MaterialTheme.shapes.medium
        ) {
            InternalBrowserContent(task, onTaskEvent, searchUrlTemplate, onDismiss)
        }
    }
}

private data class BrowserNavigationKey(val taskId: String, val navigationId: Long, val url: String)
private data class BrowserHistoryCommand(val url: String)

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InternalBrowserContent(
    task: BrowserTask,
    onTaskEvent: (BrowserTaskEvent) -> Unit,
    searchUrlTemplate: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val latestTask by rememberUpdatedState(task)
    val latestOnEvent by rememberUpdatedState(onTaskEvent)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loadedNavigation by remember { mutableStateOf<BrowserNavigationKey?>(null) }
    var historyCommand by remember { mutableStateOf<BrowserHistoryCommand?>(null) }
    var activeHistoryCommand by remember { mutableStateOf<BrowserHistoryCommand?>(null) }
    var navigationHistory by remember { mutableStateOf<List<String>>(emptyList()) }
    var pageTitle by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf(task.query.orEmpty()) }
    var searchFocused by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var rendererGone by remember { mutableStateOf(false) }
    var rendererEpoch by remember { mutableIntStateOf(0) }
    val disposedViews = remember { java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>()) }

    // These strings are consumed from non-composable scopes (local functions, event
    // callbacks and WebViewClient callbacks), so they are resolved here once and captured.
    val invalidSearchMessage = stringResource(R.string.internal_browser_dialog_invalid_search)
    val navigationOriginNotApprovedMessage =
        stringResource(R.string.internal_browser_dialog_navigation_origin_not_approved)
    val navigationDeclinedMessage = stringResource(R.string.internal_browser_dialog_navigation_declined)
    val downloadBlockedMessage = stringResource(R.string.internal_browser_dialog_download_blocked)
    val rendererStoppedMessage = stringResource(R.string.internal_browser_dialog_renderer_stopped)

    fun disposeView(view: WebView) {
        if (!disposedViews.add(view)) return
        runCatching { view.stopLoading() }
        view.webChromeClient = null
        runCatching { view.destroy() }
        if (webView === view) {
            webView = null
            loadedNavigation = null
        }
    }

    fun emit(
        action: BrowserTaskAction,
        url: String? = null,
        message: String? = null,
        query: String? = null,
        userInitiated: Boolean = false,
        expected: BrowserNavigationKey? = null
    ) {
        val current = latestTask
        if (expected != null && (expected.taskId != current.taskId || expected.navigationId != current.navigationId)) return
        latestOnEvent(BrowserTaskEvent(
            current.taskId, current.navigationId, action, url, message, query, userInitiated
        ))
    }

    fun close() {
        webView?.stopLoading()
        historyCommand = null
        emit(BrowserTaskAction.CANCEL)
        latestOnDismiss()
    }

    fun requestNavigation(url: String, userInitiated: Boolean, query: String? = null) {
        if (!latestTask.windowVisible || latestTask.phase == BrowserTaskPhase.CANCELLED) return
        webView?.stopLoading()
        emit(BrowserTaskAction.REQUEST_NAVIGATION, url = url, query = query, userInitiated = userInitiated)
    }

    fun goBack() {
        if (navigationHistory.size <= 1) {
            close()
            return
        }
        val url = navigationHistory[navigationHistory.lastIndex - 1]
        historyCommand = BrowserHistoryCommand(url)
        requestNavigation(url, userInitiated = true)
    }

    fun submitSearch() {
        val url = InternalBrowserUrlPolicy.buildSearchUrl(searchUrlTemplate, searchQuery)
        if (url == null) {
            localError = invalidSearchMessage
            return
        }
        localError = null
        searchExpanded = false
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        requestNavigation(url, userInitiated = true, query = searchQuery.trim())
    }

    BackHandler {
        if (searchFocused) {
            keyboardController?.hide()
            focusManager.clearFocus(force = true)
            searchFocused = false
        } else goBack()
    }
    ConsumeImeBackHandler()

    LaunchedEffect(task.taskId) {
        if (task.phase == BrowserTaskPhase.QUEUED) emit(BrowserTaskAction.VISIBLE)
        if (rendererGone && !task.isTerminal) {
            rendererGone = false
            rendererEpoch += 1
        }
    }
    LaunchedEffect(task.taskId, task.navigationId, task.phase, task.windowVisible, webView) {
        val view = webView ?: return@LaunchedEffect
        val url = task.currentUrl
        if (!task.windowVisible || task.phase == BrowserTaskPhase.AWAITING_CONFIRMATION || task.isTerminal) {
            view.stopLoading()
            return@LaunchedEffect
        }
        if (url == null || (task.phase != BrowserTaskPhase.NAVIGATING && task.phase != BrowserTaskPhase.SEARCHING)) return@LaunchedEffect
        if (!InternalBrowserUrlPolicy.allowsNavigation(task.initialUrl, url, additionalApprovedOrigins = task.approvedOrigins)) {
            emit(BrowserTaskAction.FAIL, message = navigationOriginNotApprovedMessage)
            return@LaunchedEffect
        }
        val navigation = BrowserNavigationKey(task.taskId, task.navigationId, url)
        if (loadedNavigation == navigation) return@LaunchedEffect
        view.stopLoading()
        loadedNavigation = navigation
        localError = null
        progress = 0
        val command = historyCommand
        historyCommand = null
        activeHistoryCommand = command?.takeIf { it.url == url }
        view.loadUrl(url)
    }
    val loading = task.phase == BrowserTaskPhase.NAVIGATING || task.phase == BrowserTaskPhase.SEARCHING
    val currentUrl = task.currentUrl ?: task.initialUrl
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            McaIconButton(contentDescription = stringResource(R.string.internal_browser_dialog_back), onClick = { goBack() }, modifier = Modifier.size(48.dp), glyphSize = McaIconSize.L) {
                Icon(McaIcons.Back, contentDescription = null)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(pageTitle.ifBlank { InternalBrowserUrlPolicy.allowedHost(currentUrl).orEmpty() },
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(currentUrl, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            McaIconButton(contentDescription = stringResource(R.string.internal_browser_dialog_search_web), onClick = { searchExpanded = !searchExpanded }, modifier = Modifier.size(48.dp), glyphSize = McaIconSize.L) {
                Icon(McaIcons.Search, contentDescription = null)
            }
            McaIconButton(
                contentDescription = stringResource(R.string.internal_browser_dialog_reload_web),
                onClick = {
                    if (task.phase == BrowserTaskPhase.FAILED || task.phase == BrowserTaskPhase.BLOCKED) {
                        emit(BrowserTaskAction.RETRY)
                    } else {
                        requestNavigation(currentUrl, userInitiated = true)
                    }
                }, modifier = Modifier.size(48.dp), glyphSize = McaIconSize.L
            ) { Icon(McaIcons.Refresh, contentDescription = null) }
            McaIconButton(contentDescription = stringResource(R.string.internal_browser_dialog_close_web), onClick = { close() }, modifier = Modifier.size(48.dp), glyphSize = McaIconSize.L) {
                Icon(McaIcons.Close, contentDescription = null)
            }
        }
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(task.phase.browserLabel(), style = MaterialTheme.typography.labelMedium)
            task.query?.takeIf { it.isNotBlank() }?.let {
                Text(it, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            McaIconButton(contentDescription = stringResource(R.string.internal_browser_dialog_zoom_out_web), onClick = { webView?.zoomOut() }, modifier = Modifier.size(48.dp), glyphSize = McaIconSize.L) {
                Icon(McaIcons.ZoomOut, contentDescription = null)
            }
            McaIconButton(contentDescription = stringResource(R.string.internal_browser_dialog_zoom_in_web), onClick = { webView?.zoomIn() }, modifier = Modifier.size(48.dp), glyphSize = McaIconSize.L) {
                Icon(McaIcons.ZoomIn, contentDescription = null)
            }
        }
        if (searchExpanded) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                // Shared field so the browser search bar carries the one-tap clear affordance used
                // everywhere else; the adjacent search button keeps its own icon, which is why this
                // did not need a separate trailing-icon decision.
                McaTextField(value = searchQuery, onValueChange = { searchQuery = it.take(512) },
                    modifier = Modifier.weight(1f).onFocusChanged { searchFocused = it.isFocused },
                    singleLine = true, label = { Text(stringResource(R.string.internal_browser_dialog_search_keywords_label)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitSearch() }))
                McaIconButton(contentDescription = stringResource(R.string.internal_browser_dialog_start_search), onClick = { submitSearch() }, glyphSize = McaIconSize.L) {
                    Icon(McaIcons.Search, contentDescription = null)
                }
            }
        }
        if (task.phase == BrowserTaskPhase.AWAITING_CONFIRMATION) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.internal_browser_dialog_new_source_title), style = MaterialTheme.typography.titleSmall)
                Text(task.pendingUrl.orEmpty(), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McaButton(style = McaButtonStyle.Text,onClick = { emit(BrowserTaskAction.CONFIRM_NAVIGATION, userInitiated = true) }) {
                        Icon(McaIcons.Check, contentDescription = null, modifier = Modifier.size(McaIconSize.Xs))
                        Text(stringResource(R.string.internal_browser_dialog_visit), modifier = Modifier.padding(start = 4.dp))
                    }
                    McaButton(style = McaButtonStyle.Text,onClick = { emit(BrowserTaskAction.REJECT_NAVIGATION, message = navigationDeclinedMessage) }) {
                        Icon(McaIcons.Close, contentDescription = null, modifier = Modifier.size(McaIconSize.Xs))
                        Text(stringResource(R.string.internal_browser_dialog_decline_navigation), modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
        }
        task.events.takeLast(2).forEach { event ->
            val eventPhaseLabel = event.phase.browserLabel()
            Text("$eventPhaseLabel · ${event.url.orEmpty()}",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (loading) LinearProgressIndicator(progress = { progress.coerceIn(0, 100) / 100f },
            modifier = Modifier.fillMaxWidth().height(2.dp))
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (!rendererGone) key(rendererEpoch, task.taskId, task.navigationId) {
                AndroidView(modifier = Modifier.fillMaxSize(), factory = {
                    // A fresh main-navigation renderer owns immutable callback identity.
                    val ownedNavigation = BrowserNavigationKey(task.taskId, task.navigationId, currentUrl)
                    WebView(context).apply {
                        webView = this
                        loadedNavigation = null
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            builtInZoomControls = true
                            displayZoomControls = false
                            allowFileAccess = false
                            allowContentAccess = false
                            allowUniversalAccessFromFileURLs = false
                            allowFileAccessFromFileURLs = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            setSupportMultipleWindows(false)
                            setGeolocationEnabled(false)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
                        }
                        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                        setDownloadListener { _, _, _, _, _ -> localError = downloadBlockedMessage }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (!request.isForMainFrame) return false
                                val url = request.url.toString()
                                val current = latestTask
                                if (ownedNavigation.taskId != current.taskId || ownedNavigation.navigationId != current.navigationId) return true
                                if (url == current.currentUrl && loadedNavigation?.taskId == current.taskId &&
                                    loadedNavigation?.navigationId == current.navigationId && !current.isTerminal
                                ) return false
                                view.stopLoading()
                                emit(BrowserTaskAction.REQUEST_NAVIGATION, url = url,
                                    userInitiated = request.hasGesture(), expected = ownedNavigation)
                                return true
                            }
                            @Suppress("DEPRECATION")
                            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                                val current = latestTask
                                if (ownedNavigation.taskId != current.taskId || ownedNavigation.navigationId != current.navigationId) return true
                                if (url == current.currentUrl && loadedNavigation?.taskId == current.taskId &&
                                    loadedNavigation?.navigationId == current.navigationId && !current.isTerminal
                                ) return false
                                view.stopLoading()
                                emit(BrowserTaskAction.REQUEST_NAVIGATION, url = url,
                                    userInitiated = view.hitTestResult.type != WebView.HitTestResult.UNKNOWN_TYPE,
                                    expected = ownedNavigation)
                                return true
                            }
                            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                val expected = ownedNavigation
                                val current = latestTask
                                if (expected.taskId != current.taskId || expected.navigationId != current.navigationId || current.isTerminal) {
                                    view.stopLoading()
                                    return
                                }
                                if (url != expected.url || !InternalBrowserUrlPolicy.allowsNavigation(
                                    current.initialUrl, url, additionalApprovedOrigins = current.approvedOrigins
                                )) {
                                    view.stopLoading()
                                    emit(BrowserTaskAction.REQUEST_NAVIGATION, url = url, expected = expected)
                                } else progress = 0
                            }
                            override fun onPageFinished(view: WebView, url: String) {
                                val expected = ownedNavigation
                                if (url != expected.url || view.url != url) return
                                if (expected.taskId != latestTask.taskId || expected.navigationId != latestTask.navigationId || latestTask.isTerminal) return
                                if (activeHistoryCommand?.url == url && navigationHistory.size > 1) {
                                    navigationHistory = navigationHistory.dropLast(1)
                                } else if (navigationHistory.lastOrNull() != url) {
                                    navigationHistory = (navigationHistory + url).takeLast(100)
                                }
                                activeHistoryCommand = null
                                progress = 100
                                emit(BrowserTaskAction.COMPLETE, url = url, expected = expected)
                            }
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame && request.url.toString() == ownedNavigation.url) {
                                    emit(
                                        BrowserTaskAction.FAIL,
                                        message = context.getString(
                                            R.string.internal_browser_dialog_load_failed,
                                            error.errorCode,
                                            error.description
                                        ),
                                        expected = ownedNavigation
                                    )
                                }
                            }
                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                                if (request.isForMainFrame && request.url.toString() == ownedNavigation.url) {
                                    emit(
                                        BrowserTaskAction.FAIL,
                                        message = context.getString(
                                            R.string.internal_browser_dialog_http_error,
                                            errorResponse.statusCode
                                        ),
                                        expected = ownedNavigation
                                    )
                                }
                            }
                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                                handler.cancel()
                                emit(
                                    BrowserTaskAction.FAIL,
                                    message = context.getString(
                                        R.string.internal_browser_dialog_ssl_error,
                                        error.primaryError
                                    ),
                                    expected = ownedNavigation
                                )
                            }
                            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                                val wasCurrent = webView === view
                                disposeView(view)
                                if (wasCurrent) {
                                    rendererGone = true
                                }
                                emit(BrowserTaskAction.FAIL, message = rendererStoppedMessage, expected = ownedNavigation)
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                if (webView === view && view.url == latestTask.currentUrl && !latestTask.isTerminal) progress = newProgress
                            }
                            override fun onReceivedTitle(view: WebView, title: String?) {
                                if (webView === view && view.url == latestTask.currentUrl) pageTitle = title.orEmpty()
                            }
                        }
                    }
                }, onRelease = { view ->
                    disposeView(view)
                })
            }
            (localError ?: task.message)?.let { message ->
                Surface(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                    Text(message, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (loading && progress == 0) CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).size(28.dp))
        }
    }
}

// Every call site of this helper sits inside composition, so the label resolution can
// live here instead of leaking a non-composable string table into the callers.
@Composable
private fun BrowserTaskPhase.browserLabel(): String = when (this) {
    BrowserTaskPhase.QUEUED -> stringResource(R.string.internal_browser_dialog_phase_queued)
    BrowserTaskPhase.SEARCHING -> stringResource(R.string.internal_browser_dialog_phase_searching)
    BrowserTaskPhase.AWAITING_CONFIRMATION ->
        stringResource(R.string.internal_browser_dialog_phase_awaiting_confirmation)
    BrowserTaskPhase.NAVIGATING -> stringResource(R.string.internal_browser_dialog_phase_navigating)
    BrowserTaskPhase.COMPLETED -> stringResource(R.string.internal_browser_dialog_phase_completed)
    BrowserTaskPhase.CANCELLED -> stringResource(R.string.internal_browser_dialog_phase_cancelled)
    BrowserTaskPhase.BLOCKED -> stringResource(R.string.internal_browser_dialog_phase_blocked)
    BrowserTaskPhase.FAILED -> stringResource(R.string.internal_browser_dialog_phase_failed)
}
