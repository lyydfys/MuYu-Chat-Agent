package com.muyuchat.mca

import org.json.JSONObject

/**
 * Serialization of one accelerator sweep (SP-UPDATE-ACCEL), split out of the prober so the
 * execution/scheduling owner stays inside its file budget and the cache format stays pure and
 * unit-testable.
 *
 * `assetUrl` makes an asset sweep self-invalidating: a new release has a new asset URL, so old
 * measured numbers are never ranked against a file that no longer exists. Decoding drops unknown
 * hosts, stale entries and a mismatched asset URL; an unreadable value yields `null` and a fresh
 * measurement instead of an exception.
 */
internal fun encodeProbeCache(
    channel: GitHubAcceleratorChannel,
    assetUrl: String?,
    results: List<GitHubAcceleratorProbeResult>,
    testedAtMs: Long
): String {
    val entries = JSONObject()
    results.forEach { result ->
        entries.put(
            result.label,
            JSONObject()
                .put("ok", result.ok)
                .put("code", result.httpCode ?: 0)
                .put("elapsedMs", result.elapsedMs)
                .put("bytes", result.bytes)
                .put("speedBps", result.speedBytesPerSecond)
                .put("failure", result.failure ?: "")
                .put("testedAtMs", testedAtMs)
        )
    }
    return JSONObject()
        .put("version", 1)
        .put("channel", channel.wireName)
        .put("assetUrl", assetUrl ?: "")
        .put("entries", entries)
        .toString()
}

/** Decodes a stored sweep, dropping unknown hosts, stale entries and a mismatched asset URL. */
internal fun decodeProbeCache(
    raw: String?,
    channel: GitHubAcceleratorChannel,
    assetUrl: String?,
    nowMs: Long
): List<GitHubAcceleratorProbeResult>? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val root = JSONObject(raw)
        if (root.optInt("version", 0) != 1) return null
        if (root.optString("channel") != channel.wireName) return null
        if (channel == GitHubAcceleratorChannel.ASSET &&
            root.optString("assetUrl") != assetUrl.orEmpty()
        ) {
            return null
        }
        val entries = root.optJSONObject("entries") ?: return null
        val hosts = entries.keys()
        val results = buildList {
            while (hosts.hasNext()) {
                val host = hosts.next()
                val accelerator = githubAcceleratorOf(host) ?: continue
                val entry = entries.optJSONObject(host) ?: continue
                val testedAtMs = entry.optLong("testedAtMs", 0L)
                if (nowMs - testedAtMs > GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS) continue
                if (testedAtMs > nowMs) continue
                add(
                    GitHubAcceleratorProbeResult(
                        accelerator = accelerator,
                        channel = channel,
                        ok = entry.optBoolean("ok", false),
                        httpCode = entry.optInt("code", 0).takeIf { it > 0 },
                        elapsedMs = entry.optLong("elapsedMs", 0L),
                        bytes = entry.optLong("bytes", 0L),
                        speedBytesPerSecond = entry.optLong("speedBps", 0L),
                        failure = entry.optString("failure").takeIf(String::isNotBlank)
                    )
                )
            }
        }
        results.ifEmpty { null }
    }.getOrNull()
}

private fun githubAcceleratorOf(host: String): GitHubAccelerator? =
    GITHUB_ACCELERATORS.firstOrNull { it.host.equals(host, ignoreCase = true) }
