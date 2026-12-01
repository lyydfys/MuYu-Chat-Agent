package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.rememberMcaHaptics
import android.os.SystemClock
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll




import com.muyuchat.core.designsystem.McaDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
internal fun ImagePromptTagDictionaryManagerDialog(
    session: ImagePromptTagAutocompleteUiSession,
    onDismiss: () -> Unit,
    onImportTags: () -> Unit,
    onImportTranslations: () -> Unit,
    onClear: (ImagePromptTagDictionaryKind) -> Unit,
    onEnabledChange: (Boolean) -> Unit
) {
    val haptics = rememberMcaHaptics()
    McaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.image_prompt_tag_dictionary_manager_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .toggleable(
                            value = session.enabled,
                            enabled = !session.busy,
                            role = Role.Switch,
                            onValueChange = { enabled ->
                                haptics.toggle(enabled)
                                onEnabledChange(enabled)
                            }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.image_prompt_tag_dictionary_manager_enable_autocomplete),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            stringResource(R.string.image_prompt_tag_dictionary_manager_shared_dictionary_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    McaSwitch(
                        checked = session.enabled,
                        onCheckedChange = null,
                        enabled = !session.busy
                    )
                }

                HorizontalDivider()
                DictionaryStateSection(
                    title = stringResource(R.string.image_prompt_tag_dictionary_manager_main_dictionary_title),
                    supportingText = imagePromptTagDictionaryStateText(session.status.tags),
                    configured = session.status.tags !is ImagePromptTagDictionaryState.NotConfigured,
                    busy = session.busy,
                    onImport = onImportTags,
                    onClear = { onClear(ImagePromptTagDictionaryKind.TAGS) }
                )
                HorizontalDivider()
                DictionaryStateSection(
                    title = stringResource(R.string.image_prompt_tag_dictionary_manager_translation_dictionary_title),
                    supportingText = imagePromptTagDictionaryStateText(session.status.translations),
                    configured = session.status.translations !is ImagePromptTagDictionaryState.NotConfigured,
                    busy = session.busy,
                    onImport = onImportTranslations,
                    onClear = { onClear(ImagePromptTagDictionaryKind.TRANSLATIONS) }
                )

                if (session.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                session.notice?.let { notice ->
                    Text(
                        notice.text,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (notice is ImagePromptTagUiNotice.Error) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET_DP)
            ) { Text(stringResource(R.string.image_prompt_tag_dictionary_manager_done)) }
        }
    )
}

@Composable
private fun DictionaryStateSection(
    title: String,
    supportingText: String,
    configured: Boolean,
    busy: Boolean,
    onImport: () -> Unit,
    onClear: () -> Unit
) {
    val importActionLabel = if (configured) {
        stringResource(R.string.image_prompt_tag_dictionary_manager_replace_csv)
    } else {
        stringResource(R.string.image_prompt_tag_dictionary_manager_import_csv)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(
            supportingText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            McaButton(style = McaButtonStyle.Text,
                onClick = onImport,
                enabled = !busy,
                modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET_DP)
            ) { Text(importActionLabel) }
            if (configured) {
                McaButton(style = McaButtonStyle.Text,
                    onClick = onClear,
                    enabled = !busy,
                    contentColor = MaterialTheme.colorScheme.error,
                    modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET_DP)
                ) { Text(stringResource(R.string.image_prompt_tag_dictionary_manager_clear)) }
            }
        }
    }
}

