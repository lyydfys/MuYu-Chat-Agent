package com.muyuchat.feature.chat

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A completed answer owns its preview. Changing source, message or conversation closes it. */
@Composable
internal fun ChatHtmlPreviewActions(identity: ChatMessageIdentity, content: String) {
    if (!remember(content) { mayContainChatHtml(content) }) return
    key(identity, content) {
        val documents by produceState(emptyList<ChatHtmlDocument>()) {
            value = withContext(Dispatchers.Default) { chatHtmlDocuments(content) }
        }
        var selected by remember { mutableStateOf<ChatHtmlDocument?>(null) }
        if (documents.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(documents) { index, document ->
                    val name = if (documents.size == 1) document.kind else "${document.kind} ${index + 1}"
                    McaButton(
                        onClick = { selected = document },
                        style = McaButtonStyle.Tonal,
                        modifier = Modifier.testTag("chat.html.open.$index").heightIn(min = 48.dp)
                    ) {
                        Icon(McaIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.chat_html_open, name))
                    }
                }
            }
        }
        selected?.let { document -> ChatHtmlPreviewDialog(document) { selected = null } }
    }
}

@Composable
private fun ChatHtmlPreviewDialog(document: ChatHtmlDocument, dismiss: () -> Unit) {
    val preview by produceState<ChatHtmlDocument?>(null, document) {
        value = withContext(Dispatchers.Default) {
            val recovered = if (document.kind == "HTML") ChatHtmlAnimationRecovery.recover(document.source) else null
            if (recovered == null) document else document.copy(source = recovered)
        }
    }
    var source by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var unavailable by remember { mutableStateOf(false) }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize().testTag("chat.html.dialog")) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    McaIconButton(
                        contentDescription = stringResource(R.string.chat_html_close),
                        onClick = dismiss, modifier = Modifier.testTag("chat.html.close")
                    ) { Icon(McaIcons.Close, contentDescription = null) }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                        PreviewTab(R.string.chat_html_preview, "preview", !source) { source = false }
                        PreviewTab(R.string.chat_html_source, "source", source) { source = true }
                    }
                    if (!source) {
                        McaIconButton(
                            contentDescription = stringResource(R.string.chat_html_restart),
                            onClick = { revision++; unavailable = false },
                            modifier = Modifier.testTag("chat.html.restart")
                        ) { Icon(McaIcons.Replay, contentDescription = null) }
                    }
                    CopyPreviewSource(document)
                }
                HorizontalDivider()
                if (!source && preview != null && preview !== document && !unavailable) {
                    Text(stringResource(R.string.chat_html_recovered), modifier = Modifier.padding(horizontal = 12.dp))
                }
                when {
                    source -> SelectionContainer {
                        Text(
                            text = document.source,
                            fontFamily = FontFamily.Monospace,
                            style = ChatTextMetrics.code(),
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(16.dp).testTag("chat.html.text")
                        )
                    }
                    unavailable -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.chat_html_unavailable))
                    }
                    preview == null -> Unit
                    else -> key(revision) {
                        ChatHtmlPreviewSurface(
                            document = requireNotNull(preview),
                            modifier = Modifier.fillMaxSize().testTag("chat.html.surface"),
                            onUnavailable = { unavailable = true }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewTab(label: Int, tag: String, selected: Boolean, onClick: () -> Unit) {
    McaButton(
        onClick = onClick,
        style = if (selected) McaButtonStyle.Tonal else McaButtonStyle.Text,
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag("chat.html.$tag").semantics {
            role = Role.Tab
            this.selected = selected
        }
    ) { Text(stringResource(label)) }
}

@Composable
private fun CopyPreviewSource(document: ChatHtmlDocument) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }
    McaIconButton(
        contentDescription = stringResource(
            if (copied) R.string.chat_markdown_block_renderers_copied_code_description
            else R.string.chat_markdown_block_renderers_copy_code_description
        ),
        modifier = Modifier.testTag("chat.html.copy"),
        onClick = {
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(document.kind, document.source)))
                copied = true
            }
        }
    ) { Icon(if (copied) McaIcons.Check else McaIcons.ContentCopy, contentDescription = null) }
}
