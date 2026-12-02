package com.muyuchat.mca

/**
 * One ordered download candidate produced from the SP-FAST-UPDATE asset ranking.
 *
 * The update flow used to hand the downloader a list of bare URLs. A sharded download needs more
 * than the URL: it must know which lines actually answered `206 Partial Content` (only those may
 * source a chunk) and it must know the measured phase-2 throughput (the order in which lines are
 * tried). [label] stays the stable host identity used by logs, the cold list and the UI.
 *
 * This file owns only the pure ordering from a ranked probe sweep; the download itself lives in
 * `AppUpdateParallelDownloader.kt`.
 */
internal data class AppUpdateDownloadLine(
    val url: String,
    val label: String,
    /** True only when the probe saw `206`; such a line can serve a byte range. */
    val supportsRange: Boolean,
    /** Phase-2 throughput (0 for a phase-1-only legacy line). Used only for ordering/diagnostics. */
    val throughputBytesPerSecond: Long = 0L,
    /** Non-null for a catalog accelerator line, null for the direct GitHub URL. */
    val accelerator: GitHubAccelerator? = null
)

/** Label of the direct (unwrapped) GitHub URL; never an accelerator host. */
internal const val APP_UPDATE_DIRECT_LABEL = "direct"

/**
 * Builds the ordered candidate list consumed by [AppUpdateDownloader]: every accepted measured line
 * in the prober's throughput order, then the direct URL last (it is the guaranteed-trusted origin
 * but was never measured because github.com is often unreachable). Accelerated duplicates are
 * collapsed by URL; the direct entry is always present exactly once.
 */
internal fun assetDownloadLines(
    assetUrl: String,
    ranked: List<GitHubAcceleratorProbeResult>
): List<AppUpdateDownloadLine> {
    val direct = assetUrl.trim()
    val accelerated = ranked
        .filter { probe -> probe.ok && probe.channel == GitHubAcceleratorChannel.ASSET }
        .mapNotNull { probe ->
            val url = accelerate(direct, probe.accelerator)
            if (url == direct) {
                null
            } else {
                AppUpdateDownloadLine(
                    url = url,
                    label = probe.label,
                    supportsRange = probe.supportsRange,
                    throughputBytesPerSecond = probe.throughputBytesPerSecond,
                    accelerator = probe.accelerator
                )
            }
        }
        .distinctBy { it.url }
    return accelerated + AppUpdateDownloadLine(
        url = direct,
        label = APP_UPDATE_DIRECT_LABEL,
        supportsRange = false,
        throughputBytesPerSecond = 0L,
        accelerator = null
    )
}
