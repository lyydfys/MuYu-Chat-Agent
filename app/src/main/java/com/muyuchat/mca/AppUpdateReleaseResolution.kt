package com.muyuchat.mca

import android.content.SharedPreferences
import android.os.Build

/**
 * Release -> update-state projection of the in-app update flow, split out of [AppUpdateOwner].
 *
 * These are pure functions over the release payload, the persisted preferences and the current app
 * version; they decide the visible status, the candidate and the cached accelerator display. The
 * owner keeps every state write (the candidate field, the job lifecycle and the published state),
 * and the accelerator measurement/selection stays in [GitHubAcceleratorProber] /
 * `AppUpdateAcceleratorFallback.kt`.
 */

/** Startup hydration: the restored state plus the candidate the owner must adopt. */
internal data class AppUpdateInitialState(
    val state: AppUpdateState,
    val candidate: AppUpdateCandidate?
)

/**
 * Restores the last cached release on startup. A cache parse failure returns the neutral [base]
 * state with the concrete error message instead of throwing, exactly like the previous in-owner
 * implementation.
 */
internal fun readInitialAppUpdateState(
    preferences: SharedPreferences,
    currentAppVersion: CurrentAppVersion,
    prober: GitHubAcceleratorProber
): AppUpdateInitialState {
    val base = AppUpdateState(
        currentVersionName = currentAppVersion.versionName,
        currentVersionCode = currentAppVersion.versionCode,
        autoCheckEnabled = preferences.getBoolean(APP_UPDATE_AUTO_CHECK_KEY, true),
        lastCheckedAtMillis = preferences.getLong(APP_UPDATE_LAST_CHECKED_KEY, 0L),
        acceleratorColdCount = prober.coldSet().size
    )
    val raw = preferences.getString(APP_UPDATE_RELEASE_JSON_KEY, null)
        ?.takeIf { it.isNotBlank() }
        ?: return AppUpdateInitialState(base, null)
    var adoptedCandidate: AppUpdateCandidate? = null
    return runCatching {
        val resolution = resolveAppUpdate(
            release = parseGitHubReleaseJson(raw),
            checkedAt = base.lastCheckedAtMillis,
            currentAppVersion = currentAppVersion,
            autoCheckEnabled = preferences.getBoolean(APP_UPDATE_AUTO_CHECK_KEY, true),
            supportedAbis = Build.SUPPORTED_ABIS.toList()
        )
        val candidate = resolution.candidate
        adoptedCandidate = candidate
        val verifiedKey = preferences.getString(APP_UPDATE_VERIFIED_ASSET_KEY, null)
        val expectedKey = candidate?.let { "${it.release.tagName}|${it.apkAsset?.name.orEmpty()}" }
        val state = if (candidate?.expectedSha256 == null &&
            expectedKey != null &&
            verifiedKey == expectedKey
        ) {
            resolution.state.copy(
                apkSha256 = preferences.getString(APP_UPDATE_VERIFIED_SHA256_KEY, null)
            )
        } else {
            resolution.state
        }.withCachedAcceleratorAssetLine(
            prober = prober,
            assetUrl = candidate?.apkAsset?.downloadUrl,
            checkedAt = base.lastCheckedAtMillis
        )
        AppUpdateInitialState(state, candidate)
    }.getOrElse { error ->
        AppUpdateInitialState(
            base.copy(
                status = AppUpdateStatus.ERROR,
                message = "读取缓存的更新信息失败：${error.message.orEmpty()}"
            ),
            candidate = adoptedCandidate
        )
    }
}

/**
 * Resolves one release into the state and candidate the owner publishes. Release metadata is not
 * modified here; a draft/prerelease/non-semver release keeps the same status and message rules as
 * before.
 */
internal fun resolveAppUpdate(
    release: GitHubRelease,
    checkedAt: Long,
    currentAppVersion: CurrentAppVersion,
    autoCheckEnabled: Boolean,
    supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList()
): AppUpdateResolution {
    val version = parseReleaseVersionOrNull(release.tagName)
    val candidate = buildAppUpdateCandidate(
        release = release,
        currentVersionName = currentAppVersion.versionName,
        supportedAbis = supportedAbis
    )
    val newer = version != null && version > (parseReleaseVersionOrNull(currentAppVersion.versionName) ?: ReleaseVersion(0, 0, 0))
    val status = when {
        release.draft || release.prerelease || version?.preRelease?.isNotEmpty() == true -> AppUpdateStatus.UP_TO_DATE
        version == null -> AppUpdateStatus.ERROR
        newer -> AppUpdateStatus.AVAILABLE
        else -> AppUpdateStatus.UP_TO_DATE
    }
    val releaseUrl = release.htmlUrl
        .takeIf(::isTrustedGitHubDownloadUrl)
        ?: GITHUB_RELEASE_PAGE_URL
    val apk = candidate?.apkAsset
    val canDownload = candidate?.let { value ->
        value.installable &&
            (value.expectedSha256 != null || value.checksumAsset != null)
    } == true
    val message = when {
        status == AppUpdateStatus.ERROR -> "GitHub Release 版本号无法识别。"
        status == AppUpdateStatus.AVAILABLE && apk == null -> "当前设备暂无兼容的 APK 资产，可打开 Release 页面手动查看。"
        status == AppUpdateStatus.AVAILABLE && !canDownload -> "GitHub Release 没有提供可验证的 APK SHA-256。"
        release.draft || release.prerelease || version?.preRelease?.isNotEmpty() == true -> "当前最新发布不是正式稳定版。"
        else -> null
    }
    return AppUpdateResolution(
        state = AppUpdateState(
            currentVersionName = currentAppVersion.versionName,
            currentVersionCode = currentAppVersion.versionCode,
            autoCheckEnabled = autoCheckEnabled,
            status = status,
            latestVersionName = version?.toString() ?: release.tagName,
            latestTitle = release.name,
            releaseNotes = release.body,
            releaseUrl = releaseUrl,
            apkSizeBytes = apk?.sizeBytes ?: 0L,
            apkSha256 = candidate?.expectedSha256,
            canDownload = canDownload,
            lastCheckedAtMillis = checkedAt,
            message = message
        ),
        candidate = candidate
    )
}

/**
 * Publishes the best *already measured* asset line for [assetUrl]; it never starts a network
 * sweep by itself. Startup therefore shows the last honest measurement (or 未测速) immediately
 * and leaves measuring to the explicit recheck / the download that actually needs it.
 */
internal fun AppUpdateState.withCachedAcceleratorAssetLine(
    prober: GitHubAcceleratorProber,
    assetUrl: String?,
    checkedAt: Long
): AppUpdateState {
    val best = assetUrl
        ?.let { url -> prober.cachedAssetRanking(url).firstOrNull { probe -> probe.ok } }
    return copy(
        acceleratorLabel = best?.label.orEmpty(),
        acceleratorIsDirect = false,
        acceleratorSpeedBytesPerSecond = best?.speedBytesPerSecond ?: 0L,
        acceleratorCheckedAtMillis = checkedAt,
        acceleratorProbing = false,
        acceleratorFailure = null,
        acceleratorColdCount = prober.coldSet().size
    )
}
