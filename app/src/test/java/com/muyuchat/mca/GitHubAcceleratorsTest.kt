package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract of the accelerator catalog: the 19 lines exist exactly once, wrapping is one pure
 * prefix operation, non-GitHub addresses are never touched, and the trust whitelist is the catalog
 * itself (not a second hand-written list).
 */
class GitHubAcceleratorsTest {

    private val releaseAssetUrl =
        "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.3/MCA-v0.4.3-arm64-v8a.apk"

    @Test
    fun `catalog holds the nineteen lines exactly once`() {
        val expected = listOf(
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
        )
        assertEquals(expected, GITHUB_ACCELERATORS.map { it.host })
        assertEquals(19, GITHUB_ACCELERATOR_HOSTS.size)
        assertEquals(GITHUB_ACCELERATORS.map { it.host }.toSet(), GITHUB_ACCELERATOR_HOSTS)
        assertEquals(
            GITHUB_ACCELERATORS.map { "https://${it.host}/" },
            GITHUB_ACCELERATOR_BASE_URLS
        )
    }

    @Test
    fun `accelerate prefixes once and never double prefixes`() {
        val line = GitHubAccelerator("ghproxy.icu")
        assertEquals("https://ghproxy.icu/$releaseAssetUrl", accelerate(releaseAssetUrl, line))
        // Exact one slash between the host and the wrapped URL.
        assertTrue(accelerate(releaseAssetUrl, line).startsWith("https://ghproxy.icu/https://"))
        assertFalse(accelerate(releaseAssetUrl, line).contains("//https://"))

        // A URL that already carries any catalog prefix is returned untouched.
        val already = accelerate(GITHUB_RELEASE_API_URL, line)
        assertEquals(already, accelerate(already, GitHubAccelerator("git.yylx.win")))
        // ... and its trailing query/slash bytes survive.
        val withQuery = "$releaseAssetUrl?download=1"
        assertEquals("https://ghproxy.icu/$withQuery", accelerate(withQuery, line))
    }

    @Test
    fun `only the four upstream github hosts may be rewritten`() {
        val line = GitHubAccelerator("gh-proxy.com")
        assertEquals("https://example.com/asset.apk", accelerate("https://example.com/asset.apk", line))
        assertEquals("http://github.com/owner/repo/x", accelerate("http://github.com/owner/repo/x", line))
        assertEquals("not a url", accelerate("not a url", line))
        assertEquals("", accelerate("   ", line))
        // objects / release-assets carry signed asset bytes and are rewritable per the catalog spec.
        assertEquals(
            "https://gh-proxy.com/https://objects.githubusercontent.com/a",
            accelerate("https://objects.githubusercontent.com/a", line)
        )
        assertEquals(
            "https://gh-proxy.com/https://release-assets.githubusercontent.com/a",
            accelerate("https://release-assets.githubusercontent.com/a", line)
        )
        // github-releases is trusted for direct downloads but is not a wrap target.
        assertEquals(
            "https://github-releases.githubusercontent.com/a",
            accelerate("https://github-releases.githubusercontent.com/a", line)
        )
    }

    @Test
    fun `every catalog host is trusted for this repository's data only`() {
        GITHUB_ACCELERATORS.forEach { accelerator ->
            assertTrue(
                "${accelerator.host} must be accepted for the release asset",
                isTrustedGitHubDownloadUrl(accelerate(releaseAssetUrl, accelerator))
            )
            assertTrue(
                "${accelerator.host} must be accepted for the releases API",
                isSupportedReleaseEndpoint(accelerate(GITHUB_RELEASE_API_URL, accelerator))
            )
            assertTrue(
                "${accelerator.host} wrapped URL must be recognised as proxied",
                isDomesticGitHubProxyUrl(accelerate(releaseAssetUrl, accelerator))
            )
        }
        assertFalse(isDomesticGitHubProxyUrl(releaseAssetUrl))
        assertEquals(
            releaseAssetUrl,
            acceleratedGitHubTarget(accelerate(releaseAssetUrl, GITHUB_ACCELERATORS.first()))
        )
        assertNull(acceleratedGitHubTarget("https://example.com/x"))
    }

    @Test
    fun `trust policy still rejects http user-info and non-catalog hosts`() {
        assertTrue(isTrustedGitHubDownloadUrl(releaseAssetUrl))
        assertTrue(isTrustedGitHubDownloadUrl("https://objects.githubusercontent.com/a"))
        assertTrue(isTrustedGitHubDownloadUrl("https://release-assets.githubusercontent.com/a"))
        assertTrue(isTrustedGitHubDownloadUrl("https://github-releases.githubusercontent.com/a"))

        assertFalse(isTrustedGitHubDownloadUrl("http://github.com/owner/repo/app.apk"))
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "http://ghproxy.icu/https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.3/a.apk"
            )
        )
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "https://user:pass@ghproxy.icu/https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.3/a.apk"
            )
        )
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "https://github.com:8443/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.3/a.apk"
            )
        )
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "https://github.com@evil.example/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.3/a.apk"
            )
        )
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "https://not-a-catalog-host.example/https://github.com/lyydfys/MuYu-Chat-Agent/x.apk"
            )
        )
        // Another repository must never become a download this app performs.
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "https://ghproxy.icu/https://github.com/other/repo/releases/download/v1/app.apk"
            )
        )
        assertFalse(
            isTrustedGitHubDownloadUrl(
                "https://github.com/other/repo/releases/download/v1/app.apk"
            )
        )
        assertFalse(isTrustedGitHubDownloadUrl("https://foo.githubusercontent.com/a"))
    }

    @Test
    fun `release endpoint policy allows only the official API or its wrapped form`() {
        assertTrue(isSupportedReleaseEndpoint(GITHUB_RELEASE_API_URL))
        GITHUB_ACCELERATORS.forEach { accelerator ->
            assertTrue(
                isSupportedReleaseEndpoint(accelerate(GITHUB_RELEASE_API_URL, accelerator))
            )
        }
        assertFalse(isSupportedReleaseEndpoint("https://example.com/releases/latest"))
        assertFalse(
            isSupportedReleaseEndpoint(
                "https://ghproxy.icu/https://api.github.com/repos/other/repo/releases/latest"
            )
        )
        assertFalse(isSupportedReleaseEndpoint(GITHUB_RELEASE_PAGE_URL))
        assertTrue(isTrustedGitHubReleaseNetworkUrl(GITHUB_RELEASE_API_URL))
        assertFalse(isTrustedGitHubReleaseNetworkUrl("https://example.com/x"))
    }
}
