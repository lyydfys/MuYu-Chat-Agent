package com.muyuchat.feature.modelhub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.download.ImageEngineRemoteBundleSpec
import com.muyuchat.core.download.ImageEngineRemoteBundleVariant
import java.util.Locale

/**
 * Shown before a remotely published Anima derivative bundle is downloaded.
 * The user must pick a package and accept the CircleStone non-commercial
 * license and the NVIDIA derivative notices; the full texts stay one tap away.
 */
@Composable
internal fun RemoteImageBundleLicenseDialog(
    title: String,
    spec: ImageEngineRemoteBundleSpec,
    onOpenPage: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var selectedVariantId by remember(spec.defaultVariantId) {
        mutableStateOf(spec.defaultVariantId)
    }
    val variants = remember(spec) {
        spec.variants.sortedByDescending { it.id == spec.defaultVariantId }
    }
    val dialogTitle = stringResource(R.string.recommended_model_license_dialog_title)
    val derivativeNotice = stringResource(
        R.string.recommended_model_license_dialog_derivative_weight_notice,
        title
    )
    val derivativeDisclaimer = stringResource(
        R.string.recommended_model_license_dialog_derivative_disclaimer
    )
    val packageTradeoff = stringResource(
        R.string.recommended_model_license_dialog_package_tradeoff
    )
    val diskUsage = stringResource(R.string.recommended_model_license_dialog_disk_usage)
    val commercialTerms = stringResource(
        R.string.recommended_model_license_dialog_commercial_terms
    )
    val openFullLicense = stringResource(
        R.string.recommended_model_license_dialog_open_full_license
    )
    val openAttribution = stringResource(
        R.string.recommended_model_license_dialog_open_attribution
    )
    val confirmDownload = stringResource(
        R.string.recommended_model_license_dialog_confirm_download
    )
    val cancelLabel = stringResource(R.string.recommended_model_license_dialog_cancel)
    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(dialogTitle, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(derivativeNotice)
                // i18n-exempt: 逐字保持英文的许可原文（CircleStone）与署名（NVIDIA），
                // 各语言必须完全一致，因此不进资源；见两个 strings 文件头与交付报告 skipped。
                Text(
                    "The CircleStone Model is licensed by CircleStone Labs LLC under the " +
                        "CircleStone Non-Commercial License. Copyright CircleStone Labs LLC."
                )
                Text(derivativeDisclaimer)
                Text(
                    "Licensed by NVIDIA Corporation under the NVIDIA Open Model License. " +
                        "Built on NVIDIA Cosmos."
                )
                Text(packageTradeoff)
                variants.forEach { variant ->
                    VariantOption(
                        variant = variant,
                        selected = variant.id == selectedVariantId,
                        onSelect = { selectedVariantId = variant.id }
                    )
                }
                Text(diskUsage)
                Text(commercialTerms)
                McaButton(style = McaButtonStyle.Text, onClick = { onOpenPage(spec.licenseUrl) }) {
                    Text(openFullLicense)
                }
                McaButton(style = McaButtonStyle.Text, onClick = { onOpenPage(spec.noticeUrl) }) {
                    Text(openAttribution)
                }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Primary, onClick = { onConfirm(selectedVariantId) }) {
                Text(confirmDownload)
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) {
                Text(cancelLabel)
            }
        }
    )
}

@Composable
private fun VariantOption(
    variant: ImageEngineRemoteBundleVariant,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val gb = String.format(Locale.US, "%.1f", variant.sizeBytes / 1_000_000_000.0)
    val dynamicLabel = stringResource(
        R.string.recommended_model_license_dialog_variant_dynamic_label,
        gb
    )
    val dynamicDetail = stringResource(
        R.string.recommended_model_license_dialog_variant_dynamic_detail
    )
    val fixedLabel = stringResource(
        R.string.recommended_model_license_dialog_variant_fixed_label,
        gb
    )
    val fixedDetail = stringResource(
        R.string.recommended_model_license_dialog_variant_fixed_detail
    )
    val (label, detail) = when (variant.id) {
        "dynamic" -> dynamicLabel to dynamicDetail
        "fixed" -> fixedLabel to fixedDetail
        else -> "${variant.id} · $gb GB" to variant.conditioningMode
    }
    val selectedLabel = stringResource(
        R.string.recommended_model_license_dialog_variant_selected,
        label
    )
    val selectLabel = stringResource(
        R.string.recommended_model_license_dialog_variant_select,
        label
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        McaButton(
            style = if (selected) McaButtonStyle.Primary else McaButtonStyle.Outlined,
            onClick = onSelect,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (selected) selectedLabel else selectLabel)
        }
        Text(detail)
    }
}
