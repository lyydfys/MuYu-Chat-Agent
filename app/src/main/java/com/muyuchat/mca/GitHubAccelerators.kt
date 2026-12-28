package com.muyuchat.mca

import java.net.URI
import java.util.Locale

/**
 * The single source of truth for the GitHub accelera*线路* catalog (SP-UPDATE-ACCEL).
 *
 * ## Why a catalog instead of two hard-coded mirrors
 *
 * The previous implementation pinned one proxy for the release API and one for the APK asset. Real
 * measurements show the lines are not interchangeable: some serve the Release JSON but not the
 * binary, some ignore `Range`, some are fast for small metadata and hopeless for a 600 MB APK. A
 * fixed pair therefore either works everywhere or fails as a pair, with no way to pick the line that
 * actually fits this device's network at this moment.
 *
 * This file owns the *data* (which lines exist, how a URL is wrapped, which upstream hosts may be
 * wrapped, which hosts are trusted at all). Measurement and ranking live in
 * `GitHubAcceleratorProber.kt`; the trust whitelist is **derived** from this catalog, so a new line
 * is added exactly once and can never be trusted in one place and missing from another.
 *
 * ## Wrap format
 *
 * Every line is a prefix line: `https://host/` + the original absolute URL. No query rewriting, no
 * path encoding, no provider-specific syntax, so one code path handles all 19 lines.
 */

/** Upstream hosts `accelerate()` is allowed to wrap: only addresses that carry release data. */
private val GITHUB_ACCELERATABLE_HOSTS: Set<String> = setOf(
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com"
)

/**
 * Upstream hosts accepted for a direct (unwrapped) download URL. `github-releases...` is the legacy
 * CDN name older release metadata still uses; it is trusted but never wrapped, because the four
 * acceleratable hosts above are the ones the current release pipeline emits.
 *
 * `github.com` is repository-scoped here (stricter than the old host-only check): a release payload
 * that names another repository must never become a download this app performs. The signed artifact
 * CDN hosts carry no repository prefix in their paths, so their path is not repository-checked.
 */
private val GITHUB_DIRECT_DOWNLOAD_HOSTS: Set<String> = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com"
)

/** Hosts whose paths identify a repository; a wrapped or direct URL on them must match this repo. */
private val GITHUB_REPOSITORY_SCOPED_HOSTS: Set<String> = setOf(
    "github.com",
    "api.github.com",
    "raw.githubusercontent.com"
)

private const val HTTPS_SCHEME = "https://"

private const val GITHUB_REPOSITORY_WEB_PREFIX = "https://github.com/$GITHUB_RELEASE_REPOSITORY"
private const val GITHUB_REPOSITORY_API_PREFIX = "https://api.github.com/repos/$GITHUB_RELEASE_REPOSITORY"
private const val GITHUB_REPOSITORY_RAW_PREFIX = "https://raw.githubusercontent.com/$GITHUB_RELEASE_REPOSITORY"

/**
 * One candidate line. The host is both the stable machine identity (log key, preference key) and
 * the human label shown in Settings -> 更新与关于, so no second display-name table can drift.
 */
internal data class GitHubAccelerator(val host: String) {
    val baseUrl: String get() = HTTPS_SCHEME + host + "/"

    override fun toString(): String = host
}

/**
 * The 19 candidate lines, exactly as handed over for SP-UPDATE-ACCEL. Order is catalog order only:
 * it is never treated as a preference order, because runtime measurement decides that.
 */
internal val GITHUB_ACCELERATORS: List<GitHubAccelerator> = listOf(
    "git.yylx.win",
    "ghproxy.felicity.land",
    "gh.acmsz.top",
    "ghproxy.icu",
    "github.tbap.top",
    "fastgit.cc",
    "cdn.akaere.online",
    "gh-proxy.com",
    "gh.catmak.name",
    "ghproxy.net",
    "gh.monlor.com",
    "g.blfrp.cn",
    "tvv.tw",
    "gh.chjina.com",
    "gh.nxnow.top",
    "ghproxy.monkeyray.net",
    "github.ikgy.top",
    "jiashu.1win.eu.org",
    "github.ednovas.xyz"
).map(::GitHubAccelerator)

/** Derived trust set: every proxy host the app will accept, generated from [GITHUB_ACCELERATORS]. */
internal val GITHUB_ACCELERATOR_HOSTS: Set<String> =
    GITHUB_ACCELERATORS.mapTo(LinkedHashSet(), GitHubAccelerator::host)

/** Derived prefix list used to strip a line; generated from [GITHUB_ACCELERATORS] exactly once. */
internal val GITHUB_ACCELERATOR_BASE_URLS: List<String> =
    GITHUB_ACCELERATORS.map(GitHubAccelerator::baseUrl)

/**
 * Wraps [raw] through [accelerator]. A URL that is already wrapped by any catalog line is returned
 * unchanged (never double-prefixed), and a non-GitHub or non-HTTPS address is never touched.
 */
internal fun accelerate(raw: String, accelerator: GitHubAccelerator): String {
    val value = raw.trim()
    if (value.isEmpty()) return value
    if (acceleratedGitHubTarget(value) != null) return value
    if (!isAcceleratableGitHubUrl(value)) return value
    return accelerator.baseUrl + value
}

/**
 * Returns the GitHub URL wrapped by [raw] when [raw] is one of the catalog's prefix URLs whose
 * payload is a trusted GitHub HTTPS address; `null` for anything else.
 *
 * This is the only place a catalog prefix is stripped, so the trust whitelist and the wrap list
 * cannot disagree.
 */
internal fun acceleratedGitHubTarget(raw: String): String? {
    val value = raw.trim()
    GITHUB_ACCELERATOR_BASE_URLS.forEach { base ->
        if (value.startsWith(base)) {
            val remainder = value.removePrefix(base)
            if (isWrappableGitHubTarget(remainder)) return remainder
        }
    }
    return null
}

/** True when [raw] is a trusted GitHub URL wrapped by a catalog line. */
internal fun isDomesticGitHubProxyUrl(raw: String): Boolean {
    val target = acceleratedGitHubTarget(raw) ?: return false
    return isTrustedRepositoryTarget(target)
}

/**
 * HTTP(S) download trust policy. Two shapes are accepted, nothing else:
 *
 * 1. an HTTPS catalog-wrapped URL whose payload is this repository's GitHub data;
 * 2. an HTTPS URL on a trusted GitHub upstream host, without user info and on port 443.
 */
internal fun isTrustedGitHubDownloadUrl(raw: String): Boolean {
    if (isDomesticGitHubProxyUrl(raw)) return true
    return isTrustedRawGitHubUrl(raw)
}

/** Only this repository's release web path, API path and raw path may be wrapped. */
private fun isTrustedRepositoryTarget(target: String): Boolean =
    target == GITHUB_REPOSITORY_WEB_PREFIX ||
        target.startsWith("$GITHUB_REPOSITORY_WEB_PREFIX/") ||
        target.startsWith("$GITHUB_REPOSITORY_API_PREFIX/") ||
        target.startsWith("$GITHUB_REPOSITORY_RAW_PREFIX/")

/** True when [raw] is an HTTPS GitHub address a catalog line may be prepended to. */
internal fun isAcceleratableGitHubUrl(raw: String): Boolean {
    val uri = parseHttpsUri(raw) ?: return false
    return uri.host.lowercase(Locale.US) in GITHUB_ACCELERATABLE_HOSTS
}

/**
 * True when [raw] is an unwrapped HTTPS URL on a trusted GitHub upstream host.
 *
 * `github.com` stays repository-scoped, so a release payload cannot turn into a download of another
 * repository; the signed CDN hosts accept any path because their URLs carry no repository prefix.
 */
internal fun isTrustedRawGitHubUrl(raw: String): Boolean {
    val uri = parseHttpsUri(raw) ?: return false
    val host = uri.host.lowercase(Locale.US)
    if (host !in GITHUB_DIRECT_DOWNLOAD_HOSTS) return false
    return if (host in GITHUB_REPOSITORY_SCOPED_HOSTS) isTrustedRepositoryTarget(raw.trim()) else true
}

/**
 * The payload of a catalog-wrapped URL: the same HTTPS/host rules as a direct URL, so a line can
 * never wrap an address this app would refuse to fetch directly.
 */
private fun isWrappableGitHubTarget(raw: String): Boolean {
    val uri = parseHttpsUri(raw) ?: return false
    val host = uri.host.lowercase(Locale.US)
    if (host !in GITHUB_ACCELERATABLE_HOSTS) return false
    return if (host in GITHUB_REPOSITORY_SCOPED_HOSTS) isTrustedRepositoryTarget(raw.trim()) else true
}

/**
 * Parses only `https://host[:443]/...` URLs: no credentials, no alternate port, no other scheme.
 * User info is rejected instead of ignored because `https://github.com@evil.example/...` reads as a
 * different host to different parsers.
 */
private fun parseHttpsUri(raw: String): URI? {
    val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (!uri.userInfo.isNullOrBlank()) return null
    if (uri.port != -1 && uri.port != 443) return null
    val host = uri.host?.lowercase(Locale.US)
    if (host.isNullOrBlank() || !host.all { it.isLetterOrDigit() || it == '-' || it == '.' }) return null
    return uri
}

/** Release-endpoint policy: the official API URL, or that exact URL wrapped by a catalog line. */
internal fun isSupportedReleaseEndpoint(value: String): Boolean =
    value == GITHUB_RELEASE_API_URL || acceleratedGitHubTarget(value) == GITHUB_RELEASE_API_URL

/** Redirect policy of the Release-check client. */
internal fun isTrustedGitHubReleaseNetworkUrl(raw: String): Boolean =
    isSupportedReleaseEndpoint(raw) || isTrustedGitHubDownloadUrl(raw)

// OkHttp propagates IOExceptions to onFailure. Unchecked exceptions on an async
// dispatcher thread can terminate the entire process instead of failing one line.
internal fun checkGitHubRedirect(url: String, allowReleaseApi: Boolean = false) {
    val trusted = if (allowReleaseApi) isTrustedGitHubReleaseNetworkUrl(url) else isTrustedGitHubDownloadUrl(url)
    if (!trusted) throw java.io.IOException("下载线路重定向到了不受信任的地址。")
}
