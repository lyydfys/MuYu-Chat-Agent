package com.muyuchat.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTabularNumbers
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.core.designsystem.rememberMcaNotify

private const val ABOUT_AUTHOR = "lyydfys"
private const val ABOUT_REPOSITORY = "lyydfys/MuYu-Chat-Agent"
private const val ABOUT_AUTHOR_URL = "https://github.com/$ABOUT_AUTHOR"
private const val ABOUT_REPOSITORY_URL = "https://github.com/$ABOUT_REPOSITORY"
private const val ABOUT_ISSUES_URL = "$ABOUT_REPOSITORY_URL/issues"
private const val ABOUT_DONATE_URL = "$ABOUT_REPOSITORY_URL/blob/master/docs/DONATE.md"

private const val ABOUT_PREFERENCES = "mca_about_ui"
private const val ABOUT_STAR_DISMISSED_KEY = "star_dismissed"
private const val ABOUT_SKIPPED_VERSION_KEY = "skipped_version"

/**
 * Settings -> About. Reuses the existing app-update owner state; this screen never starts a second
 * update flow or persists update metadata of its own. The two UI-only preferences (star banner and
 * skipped version) stay beside the screen because they do not describe app or model state.
 */
@Composable
internal fun SettingsAboutScreen(
    state: SettingsUiState,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenRelease: () -> Unit,
    onOpenWebPage: (String) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Replay intent for the first-run guide. Defaulted so callers that do not wire onboarding still
     * compile; the tap reports intent only and never resets persisted state from the UI layer.
     */
    onReplayOnboarding: () -> Unit = {},
    /** G8: the update card moved here, so this page owns its auto-check switch as well. */
    onAutoCheckChanged: (Boolean) -> Unit = {},
    /** SP-UPDATE-ACCEL: 「重新测速」; the update owner runs one measured sweep over all lines. */
    onRecheckAccelerator: () -> Unit = {},
    /** Row-level reveal channel owned by the settings host; null keeps the page unchanged. */
    reveal: SettingsRevealState? = null
) {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences(ABOUT_PREFERENCES, Context.MODE_PRIVATE)
    }
    var starDismissed by remember {
        mutableStateOf(preferences.getBoolean(ABOUT_STAR_DISMISSED_KEY, false))
    }
    var skippedVersion by remember {
        mutableStateOf(preferences.getString(ABOUT_SKIPPED_VERSION_KEY, "").orEmpty())
    }
    var showSponsor by rememberSaveable { mutableStateOf(false) }
    var showReleaseNotes by rememberSaveable { mutableStateOf(false) }
    var showStarGuide by rememberSaveable { mutableStateOf(false) }

    val update = state.appUpdate
    val unknownVersion = stringResource(R.string.settings_about_screen_unknown)
    val currentVersion = update.currentVersionName.ifBlank { unknownVersion }
    val latestVersion = update.latestVersionName
    // `update.status` is the update owner's ASCII status code (the wire name of its own
    // `AppUpdateStatus` enum), not the sentence shown to the user: it is the stable, language
    // independent signal this page is allowed to branch on. [aboutUpdatePhaseOf] parses it once
    // here, and every decision below reads the parsed phase -- the localised `message` sentence is
    // only ever rendered, never compared.
    val phase = aboutUpdatePhaseOf(update.status)
    val hasUpdate = aboutHasUpdate(phase)
    val readyToInstall = aboutReadyToInstall(phase)
    val busy = aboutBusy(phase)
    val skipped = hasUpdate && !latestVersion.isNullOrBlank() && skippedVersion == latestVersion

    fun dismissStar() {
        starDismissed = true
        preferences.edit().putBoolean(ABOUT_STAR_DISMISSED_KEY, true).apply()
    }

    fun skipVersion() {
        val latest = latestVersion ?: return
        skippedVersion = latest
        preferences.edit().putString(ABOUT_SKIPPED_VERSION_KEY, latest).apply()
    }

    val scrollState = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = scrollState.canScrollBackward, fadeHeight = 16.dp)
            .verticalScroll(scrollState)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AboutHero(
            currentVersion = currentVersion,
            latestVersion = latestVersion,
            status = aboutStatusLabel(update),
            onCheckUpdate = onCheckUpdate,
            onOpenRelease = {
                if (update.releaseNotes.isNotBlank()) showReleaseNotes = true else onOpenRelease()
            },
            reveal = reveal
        )

        if (hasUpdate && !skipped) {
            AboutUpdateCard(
                update = update,
                currentVersion = currentVersion,
                latestVersion = latestVersion,
                readyToInstall = readyToInstall,
                busy = busy,
                onDownloadUpdate = onDownloadUpdate,
                onInstallUpdate = onInstallUpdate,
                onSkip = ::skipVersion,
                onOpenRelease = onOpenRelease
            )
        } else if (skipped) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.settings_about_screen_update_skipped, latestVersion.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    McaButton(style = McaButtonStyle.Text, onClick = onCheckUpdate) {
                        Text(stringResource(R.string.settings_about_screen_check_update))
                    }
                }
            }
        } else if (phase == AboutUpdatePhase.ERROR) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(McaHairline.Width, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        update.message?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.settings_about_screen_check_failed_retry),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    McaButton(style = McaButtonStyle.Text, onClick = onCheckUpdate) {
                        Text(stringResource(R.string.settings_about_screen_retry))
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AboutLinkCard(
                icon = McaIcons.Person,
                title = stringResource(R.string.settings_about_screen_author),
                subtitle = ABOUT_AUTHOR,
                modifier = Modifier.weight(1f).settingsRevealSpot("about.author", reveal),
                onClick = { onOpenWebPage(ABOUT_AUTHOR_URL) }
            )
            AboutLinkCard(
                icon = McaIcons.Code,
                title = stringResource(R.string.settings_about_screen_repository),
                subtitle = ABOUT_REPOSITORY,
                modifier = Modifier.weight(1f).settingsRevealSpot("about.repository", reveal),
                onClick = { onOpenWebPage(ABOUT_REPOSITORY_URL) }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AboutLinkCard(
                icon = McaIcons.Favorite,
                title = stringResource(R.string.settings_about_screen_sponsor),
                subtitle = stringResource(R.string.settings_about_screen_sponsor_subtitle),
                modifier = Modifier.weight(1f).settingsRevealSpot("about.sponsor", reveal),
                onClick = { showSponsor = true }
            )
            AboutLinkCard(
                icon = McaIcons.Feedback,
                title = stringResource(R.string.settings_about_screen_feedback),
                subtitle = stringResource(R.string.settings_about_screen_feedback_subtitle),
                modifier = Modifier.weight(1f).settingsRevealSpot("about.feedback", reveal),
                onClick = { onOpenWebPage(ABOUT_ISSUES_URL) }
            )
        }

        if (!starDismissed) {
            AboutStarBanner(
                onOpenGithub = { onOpenWebPage(ABOUT_REPOSITORY_URL) },
                onShowGuide = { showStarGuide = true },
                onDismiss = ::dismissStar
            )
        }

        // G8: the update capability now has exactly one home, on this page; the runtime page no longer
        // renders a second copy of these controls.
        AppUpdateCard(
            state = update,
            onCheckUpdate = onCheckUpdate,
            onDownloadUpdate = onDownloadUpdate,
            onInstallUpdate = onInstallUpdate,
            onOpenRelease = onOpenRelease,
            onAutoCheckChanged = onAutoCheckChanged,
            // The card moved here from the runtime page, so the index entry
            // `runtime.app_update` reveals this row; the id keeps its original prefix because it is
            // a stable identifier that persisted logs and search results may already reference.
            modifier = Modifier.settingsRevealSpot("runtime.app_update", reveal)
        )

        AboutBuildInfo(
            update = update,
            currentVersion = currentVersion,
            latestVersion = latestVersion,
            onRecheckAccelerator = onRecheckAccelerator,
            modifier = Modifier.settingsRevealSpot("about.version_info", reveal)
        )

        AboutReplayOnboardingCard(onReplayOnboarding = onReplayOnboarding)
    }

    if (showSponsor) {
        AboutSponsorDialog(
            onDismiss = { showSponsor = false },
            onOpenDonatePage = {
                showSponsor = false
                onOpenWebPage(ABOUT_DONATE_URL)
            },
            onOpenGithub = { onOpenWebPage(ABOUT_REPOSITORY_URL) },
            onOpenStarGuide = {
                showSponsor = false
                showStarGuide = true
            },
            onOpenIssues = { onOpenWebPage(ABOUT_ISSUES_URL) }
        )
    }

    if (showStarGuide) {
        AboutStarGuideDialog(
            onOpenRepository = {
                showStarGuide = false
                onOpenWebPage(ABOUT_REPOSITORY_URL)
            },
            onDismiss = { showStarGuide = false }
        )
    }

    if (showReleaseNotes) {
        AboutReleaseNotesDialog(
            notes = update.releaseNotes,
            version = latestVersion ?: currentVersion,
            onOpenRelease = {
                showReleaseNotes = false
                onOpenRelease()
            },
            onDismiss = { showReleaseNotes = false }
        )
    }
}

@Composable
private fun AboutHero(
    currentVersion: String,
    latestVersion: String?,
    status: String,
    onCheckUpdate: () -> Unit,
    onOpenRelease: () -> Unit,
    reveal: SettingsRevealState? = null
) {
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 22.dp),
        verticalSpacing = 8.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.about_logo),
                contentDescription = null,
                modifier = Modifier.size(64.dp)
            )
            Text(
                "MCA",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(R.string.settings_about_screen_tagline),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RuntimeStatusPill(
                    label = "v$currentVersion",
                    tone = RuntimeTone.ACCENT,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = onCheckUpdate,
                    modifier = Modifier.settingsRevealSpot("about.check_update", reveal)
                ) {
                    Icon(McaIcons.Refresh, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_about_screen_check_update),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                McaButton(
                    style = McaButtonStyle.Text,
                    onClick = onOpenRelease,
                    modifier = Modifier.settingsRevealSpot("about.update_history", reveal)
                ) {
                    Icon(McaIcons.History, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_about_screen_update_history),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            if (!latestVersion.isNullOrBlank() && latestVersion != currentVersion) {
                Text(
                    stringResource(R.string.settings_about_screen_latest_version, latestVersion),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun AboutUpdateCard(
    update: AppUpdateSettingsUiState,
    currentVersion: String,
    latestVersion: String?,
    readyToInstall: Boolean,
    busy: Boolean,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onSkip: () -> Unit,
    onOpenRelease: () -> Unit
) {
    // The progress line is assembled from independently translatable segments. The "·" separators
    // stay in code so the optional speed and ETA parts can appear in any language-specific order,
    // and the ETA units are resolved here because this composable owns the only call site.
    val downloadLine = stringResource(
        R.string.settings_about_screen_download_progress,
        formatUpdateBytes(update.downloadedBytes),
        formatUpdateBytes(update.downloadTotalBytes)
    )
    val speedLine = if (update.downloadSpeedBytesPerSecond > 0L) {
        " · " + stringResource(
            R.string.settings_about_screen_download_speed,
            formatUpdateSpeed(update.downloadSpeedBytesPerSecond)
        )
    } else {
        ""
    }
    val remainingSeconds = update.downloadRemainingSeconds
    val etaLine = if (remainingSeconds == null) {
        ""
    } else {
        val safe = remainingSeconds.coerceAtLeast(0L)
        val hours = safe / 3600L
        val minutes = (safe % 3600L) / 60L
        " · " + when {
            hours > 0L -> stringResource(
                R.string.settings_about_screen_eta_hours_minutes,
                hours,
                minutes
            )
            minutes > 0L -> stringResource(R.string.settings_about_screen_eta_minutes, minutes)
            else -> stringResource(
                R.string.settings_about_screen_eta_seconds,
                safe.coerceAtLeast(1L)
            )
        }
    }
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Download,
            title = stringResource(R.string.settings_about_screen_update_found, latestVersion.orEmpty()),
            tone = RuntimeTone.ONLINE
        )
        Text(
            stringResource(
                R.string.settings_about_screen_version_compare,
                currentVersion,
                latestVersion.orEmpty()
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        update.latestTitle?.takeIf { it.isNotBlank() }?.let { title ->
            Text(title, fontWeight = FontWeight.SemiBold)
        }
        update.apkSizeText.takeIf { it.isNotBlank() }?.let { size ->
            val apkSizeLine = stringResource(R.string.settings_about_screen_apk_size, size)
            Text(
                apkSizeLine,
                style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (update.downloadedBytes > 0L && update.downloadTotalBytes > 0L) {
            LinearProgressIndicator(
                progress = {
                    (update.downloadedBytes.toDouble() / update.downloadTotalBytes.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                },
                strokeCap = StrokeCap.Round,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                downloadLine + speedLine + etaLine,
                style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        update.message?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (update.releaseNotes.isNotBlank()) {
            ReleaseNotes(update.releaseNotes)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            McaButton(
                style = McaButtonStyle.Primary,
                onClick = if (readyToInstall) onInstallUpdate else onDownloadUpdate,
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        if (readyToInstall) McaIcons.InstallMobile else McaIcons.Download,
                        contentDescription = null
                    )
                }
                Text(
                    when {
                        readyToInstall -> stringResource(R.string.settings_about_screen_install)
                        busy -> stringResource(R.string.settings_about_screen_processing)
                        else -> stringResource(R.string.settings_about_screen_update_now)
                    },
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            McaButton(style = McaButtonStyle.Outlined, onClick = onSkip, enabled = !busy) {
                Text(stringResource(R.string.settings_about_screen_skip_version))
            }
        }
        McaButton(style = McaButtonStyle.Text, onClick = onOpenRelease) {
            Icon(McaIcons.OpenInNew, contentDescription = null)
            Text(
                stringResource(R.string.settings_about_screen_open_release),
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

@Composable
private fun AboutLinkCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    RuntimeSurfaceCard(
        modifier = modifier
            .heightIn(min = 120.dp)
            .mcaPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 16.dp),
        verticalSpacing = 6.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RuntimeIconPlate(icon = icon)
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun AboutStarBanner(
    onOpenGithub: () -> Unit,
    onShowGuide: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.88f),
        border = BorderStroke(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    McaIcons.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_about_screen_star_banner_title),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        stringResource(R.string.settings_about_screen_star_banner_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                McaIconButton(
                    contentDescription = stringResource(R.string.settings_about_screen_dismiss_star),
                    onClick = onDismiss
                ) {
                    Icon(McaIcons.Close, contentDescription = null)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                McaButton(style = McaButtonStyle.Text, onClick = onShowGuide) {
                    Text(stringResource(R.string.settings_about_screen_how_to_star))
                }
                McaButton(style = McaButtonStyle.Outlined, onClick = onOpenGithub) {
                    Text(stringResource(R.string.settings_about_screen_go_star))
                }
            }
        }
    }
}

@Composable
private fun AboutBuildInfo(
    update: AppUpdateSettingsUiState,
    currentVersion: String,
    latestVersion: String?,
    onRecheckAccelerator: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Info-row labels and the two switch states are resolved once here: AboutInfoRow is a plain
    // composable that takes finished strings, and the row values are chosen with an if-expression,
    // which is a conditional group rather than a lambda.
    val notChecked = stringResource(R.string.settings_about_screen_not_checked)
    val autoCheckOn = stringResource(R.string.settings_about_screen_auto_check_on)
    val autoCheckOff = stringResource(R.string.settings_about_screen_auto_check_off)
    val acceleratorNotMeasured = stringResource(R.string.settings_about_screen_accelerator_not_measured)
    val acceleratorDirect = stringResource(R.string.settings_about_screen_accelerator_direct)
    val acceleratorName = when {
        update.acceleratorIsDirect -> acceleratorDirect
        update.acceleratorLabel.isNotBlank() -> update.acceleratorLabel
        else -> acceleratorNotMeasured
    }
    val acceleratorLine = if (update.acceleratorSpeedBytesPerSecond > 0L) {
        stringResource(
            R.string.settings_about_screen_accelerator_line,
            acceleratorName,
            formatUpdateSpeed(update.acceleratorSpeedBytesPerSecond)
        )
    } else {
        stringResource(R.string.settings_about_screen_accelerator_line_short, acceleratorName)
    }
    val recheckLabel = stringResource(
        if (update.acceleratorProbing) {
            R.string.settings_about_screen_recheck_accelerator_busy
        } else {
            R.string.settings_about_screen_recheck_accelerator
        }
    )
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 8.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Info,
            title = stringResource(R.string.settings_about_screen_version_info)
        )
        HorizontalDivider(
            thickness = McaHairline.Width,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
        )
        AboutInfoRow(
            stringResource(R.string.settings_about_screen_current_version),
            "v$currentVersion"
        )
        AboutInfoRow(
            stringResource(R.string.settings_about_screen_latest_label),
            latestVersion?.let { "v$it" } ?: notChecked
        )
        AboutInfoRow(
            stringResource(R.string.settings_about_screen_last_checked),
            update.lastCheckedText.ifBlank { "—" }
        )
        AboutInfoRow(
            stringResource(R.string.settings_about_screen_auto_check),
            if (update.autoCheckEnabled) autoCheckOn else autoCheckOff
        )
        // SP-UPDATE-ACCEL: which line the update flow actually uses, and how fast it measured.
        // The row is informational; 「重新测速」 is the only action, and it is disabled while
        // another sweep is running so two sweeps cannot race the same cache keys.
        Text(
            acceleratorLine,
            style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // SP-UPDATE-COLD: cold lines are not deleted, only paused. Showing the count keeps the
        // shortened sweep explainable and tells the user 「重新测速」 can still test them.
        if (update.acceleratorColdCount > 0) {
            Text(
                stringResource(
                    R.string.settings_about_screen_accelerator_cold,
                    update.acceleratorColdCount
                ),
                style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        update.acceleratorFailure?.takeIf { it.isNotBlank() }?.let { failure ->
            Text(
                failure,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        McaButton(
            style = McaButtonStyle.Text,
            onClick = onRecheckAccelerator,
            enabled = !update.acceleratorProbing
        ) {
            if (update.acceleratorProbing) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(McaIcons.Speed, contentDescription = null)
            }
            Text(recheckLabel, modifier = Modifier.padding(start = 6.dp))
        }
        AboutInfoRow(
            stringResource(R.string.settings_about_screen_license),
            "Apache-2.0"
        )
    }
}

/**
 * Replay entry for the first-run guide.
 *
 * The tap only reports intent. Clearing the persisted "onboarding seen" flag belongs to `:app`'s
 * onboarding preference owner: this module stores no onboarding state, and a UI-local reset here
 * would be a second writer racing the real one on the next launch.
 */
@Composable
private fun AboutReplayOnboardingCard(onReplayOnboarding: () -> Unit) {
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 8.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Replay,
            title = stringResource(R.string.settings_about_screen_onboarding)
        )
        Text(
            stringResource(R.string.settings_about_screen_onboarding_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaButton(style = McaButtonStyle.Outlined, onClick = onReplayOnboarding) {
            Icon(McaIcons.Replay, contentDescription = null)
            Text(
                stringResource(R.string.settings_about_screen_onboarding_action),
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

@Composable
private fun AboutInfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        )
    }
}

@Composable
private fun AboutSponsorDialog(
    onDismiss: () -> Unit,
    onOpenDonatePage: () -> Unit,
    onOpenGithub: () -> Unit,
    onOpenStarGuide: () -> Unit,
    onOpenIssues: () -> Unit
) {
    val context = LocalContext.current
    var showQr by rememberSaveable { mutableStateOf(false) }
    // In-app feedback instead of a platform Toast: the design-system ratchet keeps the workspace
    // at zero Toast calls, and the app already installs one McaFeedbackLayer for every surface.
    // shareProject() runs from a click callback, so the chooser title and the clipboard fallback
    // message are resolved here in the composable body instead of inside the callback.
    val notify = rememberMcaNotify()
    val shareChooserTitle = stringResource(R.string.settings_about_screen_share_chooser)
    val linkCopied = stringResource(R.string.settings_about_screen_link_copied)

    fun shareProject() {
        val url = ABOUT_REPOSITORY_URL
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "MCA — MuYu Chat Agent\n$url")
        }
        val chooser = Intent.createChooser(send, shareChooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }.onFailure {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("MCA", url))
            notify(linkCopied)
        }
    }

    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.about_logo),
                    contentDescription = null,
                    modifier = Modifier.size(40.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_about_screen_sponsor),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        stringResource(R.string.settings_about_screen_star_banner_title),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                McaIconButton(
                    contentDescription = stringResource(R.string.settings_about_screen_dismiss_sponsor),
                    onClick = onDismiss
                ) {
                    Icon(McaIcons.Close, contentDescription = null)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.settings_about_screen_sponsor_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    McaButton(style = McaButtonStyle.Primary, onClick = onOpenDonatePage) {
                        Icon(McaIcons.Favorite, contentDescription = null)
                        Text(
                            stringResource(R.string.settings_about_screen_donate),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    McaButton(style = McaButtonStyle.Outlined, onClick = onOpenGithub) {
                        Icon(McaIcons.Star, contentDescription = null)
                        Text(
                            stringResource(R.string.settings_about_screen_go_star),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    McaButton(style = McaButtonStyle.Outlined, onClick = ::shareProject) {
                        Icon(McaIcons.Share, contentDescription = null)
                        Text(
                            stringResource(R.string.settings_about_screen_share_project),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    McaButton(style = McaButtonStyle.Outlined, onClick = onOpenIssues) {
                        Icon(McaIcons.Feedback, contentDescription = null)
                        Text(
                            stringResource(R.string.settings_about_screen_feedback),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
                Text(
                    stringResource(R.string.settings_about_screen_sponsor_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaButton(style = McaButtonStyle.Text, onClick = onOpenStarGuide) {
                    Text(stringResource(R.string.settings_about_screen_star_guide_hint))
                }
                McaButton(style = McaButtonStyle.Text, onClick = { showQr = !showQr }) {
                    Text(
                        if (showQr) {
                            stringResource(R.string.settings_about_screen_offline_qr_hide)
                        } else {
                            stringResource(R.string.settings_about_screen_offline_qr_show)
                        }
                    )
                }
                if (showQr) {
                    // QR labels feed both the visible caption and the accessible description built by
                    // AboutQrCode, so they are resolved here rather than inside that child composable.
                    val alipayLabel = stringResource(R.string.settings_about_screen_alipay)
                    val wechatPayLabel = stringResource(R.string.settings_about_screen_wechat_pay)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AboutQrCode(
                            drawable = R.drawable.about_alipay_qr,
                            label = alipayLabel,
                            modifier = Modifier.weight(1f)
                        )
                        AboutQrCode(
                            drawable = R.drawable.about_wechat_qr,
                            label = wechatPayLabel,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        stringResource(R.string.settings_about_screen_offline_qr_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            McaButton(style = McaButtonStyle.Outlined, onClick = onDismiss) {
                Text(stringResource(R.string.settings_about_screen_close))
            }
        }
    )
}

@Composable
private fun AboutStarGuideDialog(
    onOpenRepository: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val notify = rememberMcaNotify()
    // copyRepositoryLink() is a click callback, so the confirmation text is hoisted here.
    val repositoryCopied = stringResource(R.string.settings_about_screen_repository_copied)

    fun copyRepositoryLink() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("MCA GitHub", ABOUT_REPOSITORY_URL))
        notify(repositoryCopied)
    }

    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    McaIcons.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(stringResource(R.string.settings_about_screen_star_guide_title), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    stringResource(R.string.settings_about_screen_star_guide_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AboutStarStep(
                    index = 1,
                    title = stringResource(R.string.settings_about_screen_star_step1_title),
                    detail = stringResource(R.string.settings_about_screen_star_step1_detail)
                )
                AboutStarStep(
                    index = 2,
                    title = stringResource(R.string.settings_about_screen_star_step2_title),
                    detail = stringResource(R.string.settings_about_screen_star_step2_detail)
                )
                AboutStarStep(
                    index = 3,
                    title = stringResource(R.string.settings_about_screen_star_step3_title),
                    detail = stringResource(R.string.settings_about_screen_star_step3_detail)
                )
                Text(
                    stringResource(R.string.settings_about_screen_star_guide_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Primary, onClick = onOpenRepository) {
                Icon(McaIcons.Star, contentDescription = null)
                Text(
                    stringResource(R.string.settings_about_screen_star_guide_open),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                McaButton(style = McaButtonStyle.Text, onClick = ::copyRepositoryLink) {
                    Text(stringResource(R.string.settings_about_screen_copy_link))
                }
                McaButton(style = McaButtonStyle.Text, onClick = onDismiss) {
                    Text(stringResource(R.string.settings_about_screen_close))
                }
            }
        }
    )
}

@Composable
private fun AboutStarStep(index: Int, title: String, detail: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(24.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "$index",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AboutQrCode(drawable: Int, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Image(
            painter = painterResource(drawable),
            contentDescription = stringResource(
                R.string.settings_about_screen_qr_content_description,
                label
            ),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Fit
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AboutReleaseNotesDialog(
    notes: String,
    version: String,
    onOpenRelease: () -> Unit,
    onDismiss: () -> Unit
) {
    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.settings_about_screen_release_notes_title, version),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (notes.isBlank()) {
                    Text(
                        stringResource(R.string.settings_about_screen_release_notes_empty),
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    ReleaseNotes(notes)
                }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onOpenRelease) {
                Text(stringResource(R.string.settings_about_screen_open_release))
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) {
                Text(stringResource(R.string.settings_about_screen_close))
            }
        }
    )
}

private fun formatUpdateBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L ->
        String.format(java.util.Locale.US, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    bytes >= 1024L * 1024L ->
        String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L ->
        String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatUpdateSpeed(bytesPerSecond: Long): String =
    formatUpdateBytes(bytesPerSecond) + "/s"

/**
 * The update lifecycle as a closed set.
 *
 * `AppUpdateSettingsUiState.status` carries the update owner's ASCII status code -- the wire name of
 * its own `AppUpdateStatus` enum, published from `:app` -- so it is machine readable and does not
 * change with the display language. This enum is the single place this page parses that code; the
 * three predicates below and the error surface switch on the parsed value, so the page never tests a
 * human readable sentence to decide what it may do. [UNKNOWN] keeps an unseen code from being
 * silently treated as a known state: it is neither update-available nor busy, and the hero still
 * shows the raw code.
 */
private enum class AboutUpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY_TO_INSTALL,
    ERROR,
    UNKNOWN
}

/**
 * Parses the owner's status code. Case and surrounding whitespace are ignored; `READY` stays an
 * accepted alias for `READY_TO_INSTALL` because some publisher paths still emit it. Anything else is
 * [AboutUpdatePhase.UNKNOWN] rather than being guessed from the accompanying message text.
 */
private fun aboutUpdatePhaseOf(status: String): AboutUpdatePhase =
    when (status.trim().uppercase()) {
        "IDLE" -> AboutUpdatePhase.IDLE
        "CHECKING" -> AboutUpdatePhase.CHECKING
        "UP_TO_DATE" -> AboutUpdatePhase.UP_TO_DATE
        "AVAILABLE" -> AboutUpdatePhase.AVAILABLE
        "DOWNLOADING" -> AboutUpdatePhase.DOWNLOADING
        "VERIFYING" -> AboutUpdatePhase.VERIFYING
        "READY_TO_INSTALL", "READY" -> AboutUpdatePhase.READY_TO_INSTALL
        "ERROR" -> AboutUpdatePhase.ERROR
        else -> AboutUpdatePhase.UNKNOWN
    }

private fun aboutHasUpdate(phase: AboutUpdatePhase): Boolean =
    phase == AboutUpdatePhase.AVAILABLE ||
        phase == AboutUpdatePhase.DOWNLOADING ||
        phase == AboutUpdatePhase.VERIFYING ||
        phase == AboutUpdatePhase.READY_TO_INSTALL

private fun aboutReadyToInstall(phase: AboutUpdatePhase): Boolean =
    phase == AboutUpdatePhase.READY_TO_INSTALL

private fun aboutBusy(phase: AboutUpdatePhase): Boolean =
    phase == AboutUpdatePhase.CHECKING ||
        phase == AboutUpdatePhase.DOWNLOADING ||
        phase == AboutUpdatePhase.VERIFYING

/**
 * Presentation text for the update state shown in the hero. Composable because every branch is a
 * translated string; the branches are keyed off the ASCII status codes the update owner emits, so
 * the mapping itself stays locale-independent.
 */
@Composable
private fun aboutStatusLabel(update: AppUpdateSettingsUiState): String {
    val status = update.status.uppercase()
    val latest = update.latestVersionName
    return when {
        status == "IDLE" || status.isBlank() ->
            stringResource(R.string.settings_about_screen_status_not_checked)
        status == "CHECKING" ->
            stringResource(R.string.settings_about_screen_status_checking)
        status == "UP_TO_DATE" -> stringResource(
            R.string.settings_about_screen_status_up_to_date,
            latest ?: update.currentVersionName.ifBlank { "—" }
        )
        status == "AVAILABLE" ->
            stringResource(R.string.settings_about_screen_update_found, latest.orEmpty())
        status == "DOWNLOADING" ->
            stringResource(R.string.settings_about_screen_status_downloading)
        status == "VERIFYING" ->
            stringResource(R.string.settings_about_screen_status_verifying)
        status == "READY_TO_INSTALL" || status == "READY" ->
            stringResource(R.string.settings_about_screen_status_ready)
        status == "ERROR" -> update.message?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.settings_about_screen_status_error)
        else -> update.message?.takeIf { it.isNotBlank() } ?: update.status
    }
}
