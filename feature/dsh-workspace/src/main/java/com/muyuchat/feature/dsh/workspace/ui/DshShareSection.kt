package com.muyuchat.feature.dsh.workspace.ui

import android.content.Context
import android.content.Intent
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * The workspace WebView, reachable from the console.
 *
 * The console is a separate screen from the conversation, so without a handle it cannot ask the page for anything. Only the live view is
 * exposed and it clears on release - a stale WebView would either crash or silently share the wrong conversation.
 */
object DshWorkspaceWebViewHandle {

    private var attached: WebView? = null

    fun attach(view: WebView) {
        attached = view
    }

    /** Detaches only if this view is the attached one; a later view must not be cleared by an earlier one's teardown. */
    fun detach(view: WebView) {
        if (attached === view) attached = null
    }

    fun current(): WebView? = attached

    fun clear() {
        attached = null
    }
}

/**
 * Interprets what `evaluateJavascript` returns for the share expression.
 *
 * The result is a JSON string, and the page may answer with the literal null when its bundle is not loaded, so an absent link has to read
 * as "nothing to share" rather than as a broken one.
 */
internal fun interpretShareResult(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text == "null") return null
    val unwrapped = runCatching {
        org.json.JSONTokener(text).nextValue() as? String
    }.getOrNull()
    if (unwrapped.isNullOrBlank() || unwrapped == "null") return null
    return unwrapped
}

/**
 * Share lives here, not in the conversation.
 *
 * It used to be a contribution into the official composer dock, which put a second 分享 bar inside the official chat UI. The console is
 * MCA's own surface, so the action moved here and the official conversation is left untouched.
 */
@Composable
fun DshShareSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var status by remember { mutableStateOf<String?>(null) }

    Column(modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("分享", style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
        Text(
            status ?: "把当前对话打包成链接，从系统分享面板发出。",
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall
        )
        Row {
            TextButton(
                onClick = {
                    val webView = DshWorkspaceWebViewHandle.current()
                    if (webView == null) {
                        status = "工作区还没打开，先进入对话再回来。"
                        return@TextButton
                    }
                    status = "正在生成链接…"
                    runCatching {
                        webView.evaluateJavascript(SHARE_EXPRESSION) { raw ->
                            val link = interpretShareResult(raw)
                            status = if (link == null) {
                                "当前没有可分享的对话内容。"
                            } else {
                                share(context, link)
                                "已唤起系统分享。"
                            }
                        }
                    }.onFailure { error ->
                        status = "生成失败：" + (error.message ?: error.javaClass.simpleName)
                    }
                }
            ) {
                Text("分享当前对话")
            }
        }
    }
}

private fun share(context: Context, link: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, link)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "分享对话"))
    }
}

/**
 * The page owns the encoding (card serialisation, encryption, base64url) and the bundle exposes one entry point for it. A missing entry
 * point answers null instead of throwing, so an older bundle degrades to "nothing to share".
 */
private const val SHARE_EXPRESSION =
    "(function(){ var fn = window.__mcaShareConversation; return fn ? fn() : null; })()"
