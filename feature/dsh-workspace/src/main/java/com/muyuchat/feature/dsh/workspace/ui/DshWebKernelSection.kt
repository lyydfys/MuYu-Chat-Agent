package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.os.Build
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.R
import com.muyuchat.feature.dsh.workspace.web.DshWebKernel
import com.muyuchat.feature.dsh.workspace.web.DshWebKernelPolicy
import com.muyuchat.feature.dsh.workspace.web.DshWebKernelStore

/**
 * "DSH 网页内核" block of the console.
 *
 * Two kernels render the same authenticated URL; this row is the only place the choice is made.
 * The selected kernel is persisted, but the console always shows the *effective* one: if GeckoView
 * cannot run on this install (ABI or a build without the artifact) the block says so and the
 * workspace keeps rendering with the system WebView instead of failing.
 */
@Composable
fun DshWebKernelSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { DshWebKernelStore(context) }
    var selected by remember(store) { mutableStateOf(store.read()) }
    val abis = remember { Build.SUPPORTED_ABIS.toList() }
    val unavailable = remember(selected, abis) {
        DshWebKernelPolicy.unavailableReason(selected, abis, geckoViewPresent = true)
    }
    val effective = remember(selected, abis) {
        DshWebKernelPolicy.effectiveKernel(selected, abis, geckoViewPresent = true)
    }
    // Copy is resolved here because stringResource is only legal in a composable scope; the row
    // models and the button slots below read these values instead of calling it themselves.
    val sectionTitle = stringResource(R.string.dsh_web_kernel_section_title)
    val sectionDescription = stringResource(R.string.dsh_web_kernel_section_description)
    val effectiveLabel = stringResource(R.string.dsh_web_kernel_section_effective_label)
    val switchNote = stringResource(R.string.dsh_web_kernel_section_switch_note)

    DshConsoleBlock(
        title = sectionTitle,
        description = sectionDescription,
        modifier = modifier
    ) {
        DshConsoleRowView(
            DshConsoleRow(
                label = effectiveLabel,
                value = effective.label,
                tone = if (unavailable == null) DshConsoleTone.POSITIVE else DshConsoleTone.WARNING
            )
        )
        unavailable?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        DshWebKernel.entries.forEach { kernel ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // The "selected" suffix formats the kernel name in, so it is resolved in this
                // RowScope content lambda, which is composable.
                val kernelLabel = if (selected == kernel) {
                    stringResource(R.string.dsh_web_kernel_section_kernel_selected, kernel.label)
                } else {
                    kernel.label
                }
                McaButton(
                    // Tonal style when selected, not Primary: a disabled primary button inside a card rendered as a
                    // heavy grey bar, whereas Tonal keeps a quiet capsule pill + hairline matching the sibling option.
                    style = if (selected == kernel) McaButtonStyle.Tonal else McaButtonStyle.Outlined,
                    enabled = selected != kernel,
                    onClick = {
                        store.write(kernel)
                        selected = kernel
                    }
                ) {
                    Text(kernelLabel)
                }
            }
            Text(
                text = kernel.summary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = switchNote,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
